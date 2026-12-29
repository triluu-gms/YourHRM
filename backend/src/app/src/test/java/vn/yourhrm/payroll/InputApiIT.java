package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-PAY-029 (Phase 2 part): an API client pushes variable inputs for a pay period. The batch (source API) is
 * validated like a manual one; the same batchId with the same content is answered again without a second batch,
 * with other content refused; the batch is read and rolled back by its key. Needs {@code pay.input.api}.
 */
class InputApiIT extends PayP2Dev1TestBase {

    static final String PATH = "/api/v1/payroll/public/v1";

    @Test
    void anIdempotentBatchIsPushedReadAndRolledBack() throws Exception {
        World w = world("pay-input-api", PayrollPermissions.COMPONENT_VIEW, PayrollPermissions.COMPONENT_UPDATE,
                PayrollPermissions.INPUT_VIEW);
        component(w.admin(), "BONUS_KPI", "EARNING", "MANUAL");
        UUID role = FIX.role(w.tenant(), "PAY_API_CLIENT", false, PayrollPermissions.INPUT_API);
        TestUser client = FIX.user(w.tenant(), "api-client-" + w.suffix() + "@test.local");
        FIX.assign(client, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        String body = """
                {"batchId":"erp-2027-01-001","rows":[
                  {"employeeNo":"E-%s","componentCode":"bonus_kpi","amount":1500000.00},
                  {"employmentId":"%s","componentCode":"BONUS_KPI","qty":2,"rate":250000,"effectiveDate":"2027-01-15"}]}"""
                .formatted(w.suffix(), w.employment());

        String first = body(send(client, post(PATH + "/pay-periods/" + w.period() + "/variable-inputs"), body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.batchId").value("erp-2027-01-001"))
                .andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.rowCount").value(2))
                .andExpect(jsonPath("$.replayed").value(false))
                .andExpect(jsonPath("$.rows[0].sourceType").value("API")));
        String batch = com.jayway.jsonpath.JsonPath.read(first, "$.inputBatchId");
        // the same content again (amount written differently): the same batch, no second one
        send(client, post(PATH + "/pay-periods/" + w.period() + "/variable-inputs"),
                body.replace("1500000.00", "1500000"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.inputBatchId").value(batch));
        assertThat(ADMIN.queryForObject("select count(*) from pay.input_batch where tenant_id = ? and source = 'API'",
                Integer.class, w.tenant())).isEqualTo(1);
        // the same key with other content
        send(client, post(PATH + "/pay-periods/" + w.period() + "/variable-inputs"),
                body.replace("1500000.00", "1600000"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("batch-id-reused"));
        // validation as a manual batch, all or nothing, nothing kept for the key
        send(client, post(PATH + "/pay-periods/" + w.period() + "/variable-inputs"), """
                {"batchId":"erp-bad","rows":[{"employeeNo":"NOPE","componentCode":"BONUS_KPI","amount":1}]}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("employment-not-found"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.input_api_request where tenant_id = ? and client_key = 'erp-bad'""",
                Integer.class, w.tenant())).isZero();
        send(client, post(PATH + "/pay-periods/" + w.period() + "/variable-inputs"), """
                {"rows":[{"employeeNo":"NOPE","componentCode":"BONUS_KPI","amount":1}]}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("batch-id-required"));

        mvc.perform(get(PATH + "/variable-input-batches/erp-2027-01-001").with(as(client)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(2));
        send(client, post(PATH + "/variable-input-batches/erp-2027-01-001/rollback"), "{}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROLLED_BACK"));
        send(client, post(PATH + "/variable-input-batches/erp-2027-01-001/rollback"), "{}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROLLED_BACK"))
                .andExpect(jsonPath("$.replayed").value(true));
        // without pay.input.api
        send(w.viewer(), post(PATH + "/pay-periods/" + w.period() + "/variable-inputs"), body)
                .andExpect(status().isForbidden());
    }
}
