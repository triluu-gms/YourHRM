package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-PAY-110 (NFR-PAY-004) through the REST API: P3 values (bank account numbers) are sealed in the database and leave
 * the server masked; amounts are plaintext (X-01) but hidden from a role granted with {@code field_mask_level}
 * PII_AND_PAY, and every unmasked read of employee pay data is a {@code READ_SENSITIVE} event in Core's audit.
 */
class PayMaskingIT extends PayoutTestBase {

    int sensitiveReads(UUID tenant, String objectType, UUID objectId, UUID user) {
        return ADMIN.queryForObject("""
                select count(*) from audit.audit_event
                 where tenant_id = ? and action = 'READ_SENSITIVE' and is_sensitive_read
                   and object_type = ? and object_id = ? and actor_id = ?""", Integer.class, tenant, objectType,
                objectId, user);
    }

    @Test
    void amountsAreMaskedByLevelAndUnmaskedReadsAreAudited() throws Exception {
        World w = world("pay-masking");
        UUID maskedRole = FIX.role(w.tenant(), "PAY_MASKED", false, PayrollPermissions.RUN_VIEW);
        ADMIN.update("update core.role_permission set field_mask_level = 'PII_AND_PAY' where role_id = ?",
                maskedRole);
        TestUser masked = FIX.user(w.tenant(), "payout-masked-" + w.suffix() + "@test.local");
        FIX.assign(masked, maskedRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        String run = "/api/v1/payroll/runs/" + w.run();
        UUID empA = w.emps().get(0).employee().employmentId();

        // masked: the list, the detail and the totals without amounts; nothing is audited as read
        mvc.perform(get(run + "/employees").with(as(masked))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].employeeNo").exists())
                .andExpect(jsonPath("$[0].gross").doesNotExist())
                .andExpect(jsonPath("$[0].net").doesNotExist());
        mvc.perform(get(run + "/employees/" + empA).with(as(masked))).andExpect(status().isOk())
                .andExpect(jsonPath("$.employee.net").doesNotExist())
                .andExpect(jsonPath("$.lines[0].componentCode").exists())
                .andExpect(jsonPath("$.lines[0].amount").doesNotExist());
        mvc.perform(get(run).with(as(masked))).andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.net").doesNotExist());
        assertThat(sensitiveReads(w.tenant(), "payroll_run", w.run(), masked.userId())).isZero();

        // unmasked (default NONE): amounts shown and the read recorded
        mvc.perform(get(run + "/employees").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.employeeNo == '%s')].net".formatted(w.emps().get(0).no()))
                        .value(17500000.0));
        assertThat(sensitiveReads(w.tenant(), "payroll_run", w.run(), w.pay().userId())).isEqualTo(1);
        String detail = mvc.perform(get(run + "/employees/" + empA).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.employee.net").value(17500000.0))
                .andReturn().getResponse().getContentAsString();
        UUID runEmployee = w.emps().get(0).runEmployeeId();
        assertThat(sensitiveReads(w.tenant(), "run_employee", runEmployee, w.pay().userId())).isEqualTo(1);
        assertThat(detail).isNotEmpty();

        // bank file: the account number is sealed in the DB, masked in the detail, and the detail view is audited
        String both = template(w, "OUT-MASK", "BOTH");
        String gen = postJson(w.pay(), run + "/bank-files", "{\"templateId\":\"%s\"}".formatted(both))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID file = UUID.fromString(JsonPath.read(gen, "$.files[0].id"));
        String body = mvc.perform(get("/api/v1/payroll/bank-files/" + file).with(as(w.pay())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body).contains("****3456").doesNotContain("0071000123456").doesNotContain("1903000222333");
        assertThat(sensitiveReads(w.tenant(), "bank_payment_file", file, w.pay().userId())).isEqualTo(1);
        List<byte[]> sealed = ADMIN.queryForList("select account_no_enc from pay.bank_payment_line where file_id = ?",
                byte[].class, file);
        assertThat(sealed).hasSize(2).allSatisfy(b -> assertThat(new String(b, java.nio.charset.StandardCharsets
                .ISO_8859_1)).doesNotContain("0071000123456").doesNotContain("1903000222333"));
    }
}
