package vn.yourhrm.payroll.internal.application.privacy;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher.Subject;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.privacy.PaySealedColumnStore;
import vn.yourhrm.payroll.internal.infra.privacy.PaySealedColumnStore.SealedRow;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.api.TenantExportExclusions;
import vn.yourhrm.shared.common.crypto.SubjectKeys;

/**
 * Payroll's part of the full tenant export at offboarding (BR-SAAS-018, D-dev2-02): the clear values of the sealed
 * P3 columns of {@code pay}:
 * <ul>
 * <li>{@code pay.employee_pay_profile}: {@code tax_code_enc}, {@code si_number_enc} (copies of People's, person
 * key);</li>
 * <li>{@code pay.casual_payee}: {@code national_id_enc}, {@code tax_code_enc}, {@code account_no_enc} (casual payee
 * key);</li>
 * <li>{@code pay.bank_payment_line}: {@code account_no_enc} (person key).</li>
 * </ul>
 * {@code pay.payslip_delivery_preference.pdf_password_enc} is never exported: the payslip password is the employee's
 * secret, never shown to HR (R2-17, P15-03); it is declared excluded by design as {@code SUBJECT_SECRET}
 * ({@link Secrets}, SAAS-P2C-02), only whether and when it was set ({@code password_set_at}) is exported. A value whose subject key was
 * destroyed (crypto-shredding after an erasure) cannot be decrypted and is exported as null. Blind indexes
 * ({@code *_bidx}) are not data and are not supplied.
 */
@Configuration(proxyBeanMethods = false)
class PayExportContributors {

    /** A sealed column: database column → associated-data column of {@link PayPiiCipher}. */
    record Spec(String table, String subjectType, String subjectColumn, String keyColumn, Map<String, String> columns) {
    }

    static final Spec PAY_PROFILE = new Spec("pay.employee_pay_profile", SubjectKeys.PERSON, "person_id",
            "subject_key_version", ordered("tax_code_enc", "tax_code", "si_number_enc", "si_number"));
    static final Spec CASUAL_PAYEE = new Spec("pay.casual_payee", SubjectKeys.CASUAL_PAYEE, "id",
            "subject_key_version", ordered("national_id_enc", "national_id", "tax_code_enc", "tax_code",
                    "account_no_enc", "account_no"));
    static final Spec BANK_LINE = new Spec("pay.bank_payment_line", SubjectKeys.PERSON, "person_id",
            "subject_key_version", ordered("account_no_enc", "bank_payment_line.account_no"));

    /** The specs by table. */
    static final Map<String, Spec> SPECS = Map.of(PAY_PROFILE.table(), PAY_PROFILE, CASUAL_PAYEE.table(), CASUAL_PAYEE,
            BANK_LINE.table(), BANK_LINE);

    private static Map<String, String> ordered(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    @Bean
    TenantExportContributor payProfileExportContributor(SealedColumns sealed) {
        return of(PAY_PROFILE, sealed);
    }

    @Bean
    TenantExportContributor payCasualPayeeExportContributor(SealedColumns sealed) {
        return of(CASUAL_PAYEE, sealed);
    }

    @Bean
    TenantExportContributor payBankLineExportContributor(SealedColumns sealed) {
        return of(BANK_LINE, sealed);
    }

    /** The contributor of a spec; {@code sealed} is the (transactional) bean. */
    static TenantExportContributor of(Spec spec, SealedColumns sealed) {
        return new TenantExportContributor() {
            @Override
            public String table() {
                return spec.table();
            }

            @Override
            public Set<String> columns() {
                return spec.columns().keySet();
            }

            @Override
            public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
                return sealed.values(spec, tenantId, rowIds);
            }
        };
    }

    @Bean
    TenantExportExclusions payExportExclusions() {
        return new Secrets();
    }

    /** Payroll columns left out of the tenant export by design (SAAS-P2C-02). */
    static final class Secrets implements TenantExportExclusions {

        @Override
        public Map<String, TenantExportExclusion> excludedColumns() {
            return Map.of("pay.payslip_delivery_preference.pdf_password_enc", TenantExportExclusion.SUBJECT_SECRET);
        }
    }

    @Bean
    SealedColumns paySealedColumns(PaySealedColumnStore store, PayPiiCipher cipher) {
        return new SealedColumns(store, cipher);
    }

    /** Decrypts one page of a spec's rows in a Payroll read-only transaction. */
    static class SealedColumns {

        private final PaySealedColumnStore store;
        private final PayPiiCipher cipher;

        SealedColumns(PaySealedColumnStore store, PayPiiCipher cipher) {
            this.store = store;
            this.cipher = cipher;
        }

        @PayTransactional(readOnly = true)
        public Map<UUID, Map<String, Object>> values(Spec spec, UUID tenantId, Collection<UUID> rowIds) {
            List<SealedRow> rows = store.rows(tenantId, spec.table(), spec.subjectColumn(), spec.keyColumn(),
                    List.copyOf(spec.columns().keySet()), rowIds);
            Map<UUID, Map<String, Object>> out = new LinkedHashMap<>();
            for (SealedRow r : rows) {
                Map<String, Object> m = new LinkedHashMap<>();
                spec.columns().forEach((column, aad) -> m.put(column, open(spec, tenantId, r, column, aad)));
                out.put(r.id(), m);
            }
            return out;
        }

        private String open(Spec spec, UUID tenantId, SealedRow r, String column, String aad) {
            byte[] sealed = r.sealed().get(column);
            if (sealed == null || r.subjectId() == null) {
                return null;
            }
            try {
                return cipher.decrypt(new Subject(tenantId, spec.subjectType(), r.subjectId()), aad, sealed,
                        r.keyVersion() == null ? 1 : r.keyVersion());
            } catch (RuntimeException e) {
                return null; // key destroyed (crypto-shredded) or not readable: never the value in a message
            }
        }
    }
}
