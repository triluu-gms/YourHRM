package vn.yourhrm.core.internal.application;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.LegalEntityBankAccounts;
import vn.yourhrm.core.internal.infra.EnvelopeCipher;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Payer bank accounts of a legal entity (BR-CORE-002, US-CORE-005): bank and branch from the global master data
 * (BR-CORE-110), the account number, the account name, the currency, the purpose (salary, SI, tax, trade union,
 * general) and one default per purpose. Bank files and payroll pay groups use them as the payer side.
 *
 * <ul>
 * <li>The account number is P3 (US-CORE-121): envelope-encrypted with a tenant data key; only its last four digits
 * are stored in plain and returned.</li>
 * <li>Marking an active account as the default of its purpose clears the previous default of the legal entity for
 * that purpose.</li>
 * <li>Reads need {@code core.legal_entity.view}, changes {@code core.legal_entity.update}, both on the legal entity;
 * outside the data scope the legal entity looks missing (404). Every change is row-audited (NFR-CORE-008).</li>
 * </ul>
 * Also the {@link LegalEntityBankAccounts} read API of the other modules (no user permission check; each read runs in
 * its own transaction so a caller in another module's transaction still sees the tenant's rows).
 */
@Service
public class LegalEntityBankAccountService implements LegalEntityBankAccounts {

    static final Set<String> PURPOSES = Set.of("SALARY", "SI", "TAX", "TRADE_UNION", "GENERAL");
    private static final Pattern ACCOUNT_NO = Pattern.compile("^[A-Z0-9]{4,34}$");
    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

    /**
     * @param accountNo     required on create; on update null keeps the current number
     * @param currencyCode  null = VND
     * @param isDefault     null = false
     * @param status        ACTIVE (null) or INACTIVE
     */
    public record Input(String bankCode, String branchCode, String accountNo, String accountName,
            String currencyCode, String purpose, Boolean isDefault, String status) {
    }

    public record AccountView(UUID id, UUID legalEntityId, String bankCode, String bankShortName, String branchCode,
            String accountNoLast4, String accountName, String currencyCode, String purpose, boolean isDefault,
            String status, int version) {
    }

    private final JdbcClient jdbc;
    private final AuthorizationService authz;
    private final EnvelopeCipher cipher;

    public LegalEntityBankAccountService(JdbcClient jdbc, AuthorizationService authz, EnvelopeCipher cipher) {
        this.jdbc = jdbc;
        this.authz = authz;
        this.cipher = cipher;
    }

    // ------------------------------------------------------------------------------------ user API

    @Transactional(readOnly = true)
    public List<AccountView> list(UUID legalEntityId) {
        assertCan(CorePermissions.LEGAL_ENTITY_VIEW, legalEntityId);
        return views(legalEntityId);
    }

    @Transactional
    public AccountView create(UUID legalEntityId, Input in) {
        assertCan(CorePermissions.LEGAL_ENTITY_UPDATE, legalEntityId);
        UUID tenant = TenantContext.current().tenantId();
        lock(tenant, legalEntityId);
        Valid v = validate(in, true);
        UUID id = Ids.newId();
        if (v.isDefault()) {
            clearDefault(tenant, legalEntityId, v.purpose(), id);
        }
        jdbc.sql("""
                        insert into core.legal_entity_bank_account (tenant_id, id, legal_entity_id, bank_code, branch_code,
                               account_no_enc, account_no_last4, account_name, currency_code, purpose, is_default,
                               status, created_by, updated_by)
                        values (:t, :id, :le, :bank, :branch, :enc, :last4, :name, :cur, :purpose, :dflt, :status,
                                :actor, :actor)""")
                .param("t", tenant).param("id", id).param("le", legalEntityId).param("bank", v.bankCode())
                .param("branch", v.branchCode()).param("enc", cipher.seal(tenant, context(id), v.accountNo()))
                .param("last4", last4(v.accountNo())).param("name", v.accountName()).param("cur", v.currencyCode())
                .param("purpose", v.purpose()).param("dflt", v.isDefault()).param("status", v.status())
                .param("actor", TenantContext.current().userAccountId())
                .update();
        return view(legalEntityId, id).orElseThrow();
    }

    /** Replaces the account's settings; {@code version} is the optimistic lock. */
    @Transactional
    public AccountView update(UUID legalEntityId, UUID id, Input in, Integer version) {
        assertCan(CorePermissions.LEGAL_ENTITY_UPDATE, legalEntityId);
        UUID tenant = TenantContext.current().tenantId();
        lock(tenant, legalEntityId);
        AccountView current = view(legalEntityId, id)
                .orElseThrow(() -> ApiException.notFound("Legal entity bank account", id));
        if (version == null) {
            throw ApiException.unprocessable("version-required", "The version you edited is required");
        }
        if (version != current.version()) {
            throw ApiException.conflict("stale-version", "The bank account was changed by someone else; reload it");
        }
        Valid v = validate(in, false);
        if (v.isDefault()) {
            clearDefault(tenant, legalEntityId, v.purpose(), id);
        }
        jdbc.sql("""
                        update core.legal_entity_bank_account
                           set bank_code = :bank, branch_code = :branch,
                               account_no_enc = coalesce(:enc, account_no_enc),
                               account_no_last4 = coalesce(:last4, account_no_last4),
                               account_name = :name, currency_code = :cur, purpose = :purpose, is_default = :dflt,
                               status = :status, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("bank", v.bankCode()).param("branch", v.branchCode())
                .param("enc", v.accountNo() == null ? null : cipher.seal(tenant, context(id), v.accountNo()))
                .param("last4", v.accountNo() == null ? null : last4(v.accountNo()))
                .param("name", v.accountName()).param("cur", v.currencyCode()).param("purpose", v.purpose())
                .param("dflt", v.isDefault()).param("status", v.status())
                .param("actor", TenantContext.current().userAccountId()).param("t", tenant).param("id", id)
                .update();
        return view(legalEntityId, id).orElseThrow();
    }

    // ------------------------------------------------------------------------------------ module read API

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<BankAccount> find(UUID id) {
        return jdbc.sql(SELECT + " where a.tenant_id = :t and a.id = :id")
                .param("t", TenantContext.current().tenantId()).param("id", id)
                .query((rs, n) -> account(row(rs))).optional();
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public List<BankAccount> ofLegalEntity(UUID legalEntityId) {
        return views(legalEntityId).stream().map(LegalEntityBankAccountService::account).toList();
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<String> payerAccountNumber(UUID id) {
        UUID tenant = TenantContext.current().tenantId();
        return jdbc.sql("""
                        select account_no_enc from core.legal_entity_bank_account
                         where tenant_id = :t and id = :id and status = 'ACTIVE'""")
                .param("t", tenant).param("id", id).query(byte[].class).optional()
                .map(enc -> cipher.open(tenant, context(id), enc));
    }

    // ------------------------------------------------------------------------------------ internals

    private static final String SELECT = """
            select a.id, a.legal_entity_id, a.bank_code, b.short_name, a.branch_code, a.account_no_last4,
                   a.account_name, a.currency_code, a.purpose, a.is_default, a.status, a.version
              from core.legal_entity_bank_account a
              left join core.bank b on b.bank_code = a.bank_code""";

    private List<AccountView> views(UUID legalEntityId) {
        return jdbc.sql(SELECT + " " + """
                         where a.tenant_id = :t and a.legal_entity_id = :le
                         order by a.status, a.is_default desc, a.purpose, a.bank_code, a.id""")
                .param("t", TenantContext.current().tenantId()).param("le", legalEntityId)
                .query((rs, n) -> row(rs)).list();
    }

    private Optional<AccountView> view(UUID legalEntityId, UUID id) {
        return jdbc.sql(SELECT + " where a.tenant_id = :t and a.id = :id and a.legal_entity_id = :le")
                .param("t", TenantContext.current().tenantId()).param("id", id).param("le", legalEntityId)
                .query((rs, n) -> row(rs)).optional();
    }

    private static AccountView row(ResultSet rs) throws SQLException {
        return new AccountView(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("bank_code"), rs.getString("short_name"), rs.getString("branch_code"),
                rs.getString("account_no_last4"), rs.getString("account_name"), rs.getString("currency_code"),
                rs.getString("purpose"), rs.getBoolean("is_default"), rs.getString("status"), rs.getInt("version"));
    }

    private static BankAccount account(AccountView v) {
        return new BankAccount(v.id(), v.legalEntityId(), v.bankCode(), v.branchCode(), v.accountNoLast4(),
                v.accountName(), v.currencyCode(), v.purpose(), v.isDefault(), v.status());
    }

    private record Valid(String bankCode, String branchCode, String accountNo, String accountName,
            String currencyCode, String purpose, boolean isDefault, String status) {
    }

    private Valid validate(Input in, boolean creating) {
        if (in == null) {
            throw ApiException.unprocessable("body-required", "The bank account is required");
        }
        String bank = upper(in.bankCode());
        if (bank == null || !jdbc.sql("select exists (select 1 from core.bank where bank_code = :b and is_active)")
                .param("b", bank).query(Boolean.class).single()) {
            throw ApiException.unprocessable("unknown-bank", "The bank is not in the bank list");
        }
        String branch = upper(in.branchCode());
        if (branch != null && !jdbc.sql("""
                        select exists (select 1 from core.bank_branch where bank_code = :b and branch_code = :br
                                          and is_active)""")
                .param("b", bank).param("br", branch).query(Boolean.class).single()) {
            throw ApiException.unprocessable("unknown-bank-branch", "The branch is not a branch of the bank");
        }
        String accountNo = in.accountNo() == null ? null
                : in.accountNo().replaceAll("[\\s.-]", "").toUpperCase(Locale.ROOT);
        if (accountNo == null ? creating : !ACCOUNT_NO.matcher(accountNo).matches()) {
            throw ApiException.unprocessable("invalid-account-no", "The account number is 4 to 34 letters or digits");
        }
        String name = in.accountName() == null ? "" : in.accountName().strip();
        if (name.isEmpty() || name.length() > 200) {
            throw ApiException.unprocessable("invalid-account-name", "The account name is 1 to 200 characters");
        }
        String currency = in.currencyCode() == null ? "VND" : in.currencyCode().strip().toUpperCase(Locale.ROOT);
        // VND (the column default) is always valid; another currency must be in the master data (BR-CORE-110)
        if (!CURRENCY.matcher(currency).matches() || !"VND".equals(currency) && !jdbc.sql(
                        "select exists (select 1 from core.currency where currency_code = :c)")
                .param("c", currency).query(Boolean.class).single()) {
            throw ApiException.unprocessable("unknown-currency", "The currency is not an ISO 4217 currency");
        }
        String purpose = upper(in.purpose());
        if (purpose == null || !PURPOSES.contains(purpose)) {
            throw ApiException.unprocessable("invalid-purpose", "The purpose is one of " + PURPOSES);
        }
        String status = in.status() == null ? "ACTIVE" : in.status().strip().toUpperCase(Locale.ROOT);
        if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
            throw ApiException.unprocessable("invalid-status", "The status is ACTIVE or INACTIVE");
        }
        boolean isDefault = Boolean.TRUE.equals(in.isDefault());
        if (isDefault && "INACTIVE".equals(status)) {
            throw ApiException.unprocessable("inactive-default", "An inactive account cannot be the default");
        }
        return new Valid(bank, branch, accountNo, name, currency, purpose, isDefault, status);
    }

    private void clearDefault(UUID tenant, UUID legalEntityId, String purpose, UUID except) {
        jdbc.sql("""
                        update core.legal_entity_bank_account
                           set is_default = false, updated_by = :actor, version = version + 1
                         where tenant_id = :t and legal_entity_id = :le and purpose = :p and is_default and id <> :id""")
                .param("actor", TenantContext.current().userAccountId()).param("t", tenant).param("le", legalEntityId)
                .param("p", purpose).param("id", except)
                .update();
    }

    private void lock(UUID tenant, UUID legalEntityId) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended('core.legal_entity_bank_account:' || cast(:t as text)"
                        + " || cast(:le as text), 0))")
                .param("t", tenant).param("le", legalEntityId).query((rs, n) -> 1).single();
    }

    private void assertCan(String permission, UUID legalEntityId) {
        boolean exists = jdbc.sql("select exists (select 1 from core.legal_entity where tenant_id = :t and id = :id)")
                .param("t", TenantContext.current().tenantId()).param("id", legalEntityId)
                .query(Boolean.class).single();
        // Out of scope looks the same as missing: no existence oracle across scopes.
        if (!exists || !authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("Legal entity", legalEntityId);
        }
    }

    private static String context(UUID accountId) {
        return "core.legal_entity_bank_account.account_no|" + accountId;
    }

    private static String last4(String accountNo) {
        return accountNo.substring(accountNo.length() - 4);
    }

    private static String upper(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        return s.strip().toUpperCase(Locale.ROOT);
    }
}
