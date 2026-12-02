package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.LegalEntityBankAccounts;
import vn.yourhrm.core.internal.infra.EnvelopeCipher;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-CORE-005 (bank accounts) through the REST API: the payer accounts of a legal entity, the account number
 * envelope-encrypted (US-CORE-121) and returned as its last four digits only, one default per purpose, master-data
 * checks, data scope, and the {@link LegalEntityBankAccounts} read API.
 */
class LegalEntityBankAccountIT extends IntegrationTest {

    static final String BANK = "TBK1";

    @Autowired
    LegalEntityBankAccounts api;

    @Autowired
    EnvelopeCipher cipher;

    @BeforeAll
    static void banks() {
        ADMIN.update("insert into core.bank (bank_code, short_name, name_vi) values (?, ?, ?) on conflict do nothing",
                BANK, "Test Bank", "Ngân hàng thử nghiệm");
        ADMIN.update("""
                insert into core.bank_branch (bank_code, branch_code, name_vi) values (?, 'HN01', 'Chi nhánh Hà Nội')
                on conflict do nothing""", BANK);
    }

    static String base(UUID le) {
        return "/api/v1/core/legal-entities/" + le + "/bank-accounts";
    }

    static String account(String accountNo, String purpose, boolean isDefault, String extra) {
        return """
                {"bankCode":"%s","branchCode":"hn01","accountNo":"%s","accountName":"CONG TY TNHH THU NGHIEM",
                 "purpose":"%s","isDefault":%s%s}""".formatted(BANK, accountNo, purpose, isDefault, extra);
    }

    static <T> T in(TestUser user, Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(user.tenantId(), user.userId(), user.identityId().toString(),
                "t", "vi-VN"), call);
    }

    ResultActions send(TestUser user, String method, String path, String json) throws Exception {
        var b = "PUT".equals(method) ? put(path) : post(path);
        return mvc.perform(b.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void accountsOfALegalEntity() throws Exception {
        UUID tenant = FIX.tenant("le-bank-accounts");
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID otherLe = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "LE_ADMIN", false, CorePermissions.LEGAL_ENTITY_VIEW,
                CorePermissions.LEGAL_ENTITY_UPDATE);
        TestUser admin = FIX.user(tenant, "le-bank-admin-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "le-bank-other-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, role, "LEGAL_ENTITY", List.of(otherLe), true, TestFixtures.EPOCH, null);

        String first = send(admin, "POST", base(le), account("0011 0023-4567", "salary", true, ""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountNoLast4").value("4567"))
                .andExpect(jsonPath("$.branchCode").value("HN01"))
                .andExpect(jsonPath("$.currencyCode").value("VND"))
                .andExpect(jsonPath("$.purpose").value("SALARY"))
                .andExpect(jsonPath("$.isDefault").value(true))
                .andExpect(jsonPath("$.accountNo").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        UUID firstId = UUID.fromString(JsonPath.read(first, "$.id"));

        // the number is stored as an envelope only, and opens again with the tenant's key
        byte[] enc = ADMIN.queryForObject("""
                select account_no_enc from core.legal_entity_bank_account where tenant_id = ? and id = ?""",
                byte[].class, tenant, firstId);
        assertThat(new String(enc, StandardCharsets.ISO_8859_1)).doesNotContain("00110023");
        assertThat(cipher.open(tenant, "core.legal_entity_bank_account.account_no|" + firstId, enc))
                .isEqualTo("001100234567");

        // a second default SALARY account takes over the default
        String second = send(admin, "POST", base(le), account("99887766", "SALARY", true, ""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID secondId = UUID.fromString(JsonPath.read(second, "$.id"));
        mvc.perform(get(base(le)).with(as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(secondId.toString()))
                .andExpect(jsonPath("$[1].isDefault").value(false));

        // update keeps the number when none is sent; the version guards concurrent edits
        int version = JsonPath.read(mvc.perform(get(base(le)).with(as(admin))).andReturn().getResponse()
                .getContentAsString(), "$[1].version");
        send(admin, "PUT", base(le) + "/" + firstId, """
                {"bankCode":"%s","accountName":"CTY TNHH TN","purpose":"TAX","status":"INACTIVE","version":%d}"""
                .formatted(BANK, version))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountNoLast4").value("4567"))
                .andExpect(jsonPath("$.purpose").value("TAX"))
                .andExpect(jsonPath("$.status").value("INACTIVE"));
        send(admin, "PUT", base(le) + "/" + firstId, """
                {"bankCode":"%s","accountName":"X","purpose":"TAX","version":%d}""".formatted(BANK, version))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale-version"));

        // master data and value checks
        send(admin, "POST", base(le), account("12345678", "SALARY", false, "").replace(BANK, "NOPE"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("unknown-bank"));
        send(admin, "POST", base(le), account("12345678", "SALARY", false, "").replace("hn01", "ZZ"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown-bank-branch"));
        send(admin, "POST", base(le), account("12#4", "SALARY", false, ""))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-account-no"));
        send(admin, "POST", base(le), account("12345678", "PAYROLL", false, ""))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-purpose"));
        send(admin, "POST", base(le), account("12345678", "SALARY", true, ",\"status\":\"INACTIVE\""))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("inactive-default"));

        // outside the data scope the legal entity looks missing
        mvc.perform(get(base(le)).with(as(other))).andExpect(status().isNotFound());
        send(other, "POST", base(le), account("12345678", "SALARY", false, "")).andExpect(status().isNotFound());
        send(other, "POST", base(otherLe), account("12345678", "GENERAL", false, ""))
                .andExpect(status().isCreated());

        // the read API of the other modules
        var found = in(admin, () -> api.find(firstId)).orElseThrow();
        assertThat(found.legalEntityId()).isEqualTo(le);
        assertThat(found.active()).isFalse();
        assertThat(in(admin, () -> api.ofLegalEntity(le))).hasSize(2);
        assertThat(in(admin, () -> api.find(UUID.randomUUID()))).isEmpty();
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where object_type = 'legal_entity_bank_account'
                   and object_id = ?""", Integer.class, firstId)).isPositive();
    }
}
