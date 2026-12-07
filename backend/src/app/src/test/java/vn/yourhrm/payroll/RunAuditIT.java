package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * US-PAY-111 (BR-PAY-121): the history of a run is in Core's audit store (row audit of the configuration, inputs,
 * lifecycle, unlocks, files and journals; business actions of file generation, download and export) and the per-run
 * audit screen lists the run's audited objects to search Core's audit with.
 */
class RunAuditIT extends PayoutTestBase {

    static final List<String> ROW_AUDITED = List.of("salary_component", "component_version", "formula",
            "formula_version", "lookup_table_version", "pay_group", "pay_group_access", "employee_pay_profile",
            "input_batch", "variable_input", "payroll_run", "run_attendance_version", "run_unlock",
            "run_unlock_request", "bank_file_template", "bank_payment_file", "gl_mapping", "gl_journal");

    List<String> actions(UUID tenant, String objectType, UUID objectId) {
        return ADMIN.queryForList("""
                select action from audit.audit_event
                 where tenant_id = ? and object_type = ? and object_id = ? order by occurred_at""", String.class,
                tenant, objectType, objectId);
    }

    @Test
    void runHistoryIsAuditedAndListedForTheAuditScreen() throws Exception {
        assertThat(ADMIN.queryForList("""
                select c.relname from pg_trigger t join pg_class c on c.oid = t.tgrelid
                  join pg_namespace n on n.oid = c.relnamespace
                 where n.nspname = 'pay' and t.tgname = 'trg_row_audit'""", String.class))
                .containsAll(ROW_AUDITED);

        World w = world("pay-run-audit");
        String run = "/api/v1/payroll/runs/" + w.run();

        // a bank file generated and downloaded, a GL journal generated and exported
        String gen = postJson(w.pay(), run + "/bank-files", "{\"templateId\":\"%s\"}"
                .formatted(template(w, "OUT-AUD", "BOTH"))).andExpect(status().isCreated()).andReturn()
                .getResponse().getContentAsString();
        UUID file = UUID.fromString(JsonPath.read(gen, "$.files[0].id"));
        mvc.perform(get("/api/v1/payroll/bank-files/" + file + "/content").with(as(w.pay())))
                .andExpect(status().isOk());
        for (String[] m : new String[][] {{"BASE_SALARY", "642", "334"}, {"SI_EE", "334", "3383"},
                {"PIT", "334", "3335"}, {"SI_ER", "642", "3383"}, {"TU_ER", "642", "3382"}, {"NET_PAY", "334", "112"}}) {
            postJson(w.pay(), "/api/v1/payroll/gl-mappings", """
                    {"legalEntityId":"%s","componentCode":"%s","debitAccount":"%s","creditAccount":"%s",
                     "validFrom":"2027-01-01"}""".formatted(w.le(), m[0], m[1], m[2])).andExpect(status().isCreated());
        }
        String journal = postJson(w.pay(), run + "/gl-journals", "{}").andExpect(status().isCreated()).andReturn()
                .getResponse().getContentAsString();
        UUID gl = UUID.fromString(JsonPath.read(journal, "$.journal.id"));
        mvc.perform(get("/api/v1/payroll/gl-journals/" + gl + "/file").with(as(w.pay())))
                .andExpect(status().isOk());

        // the run: status changes (row audit) and the file / journal actions (business actions)
        assertThat(actions(w.tenant(), "payroll_run", w.run()))
                .contains("INSERT", "UPDATE", "GENERATE", "DOWNLOAD", "EXPORT");
        assertThat(actions(w.tenant(), "bank_payment_file", file)).contains("INSERT");
        assertThat(actions(w.tenant(), "gl_journal", gl)).contains("INSERT", "UPDATE");

        // the audit screen: the run's objects, then Core's audit search per object
        String objects = mvc.perform(get(run + "/audit-objects").with(as(w.pay()))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(objects, "$.objects[*].objectType"))
                .contains("payroll_run", "bank_payment_file", "gl_journal");
        assertThat(JsonPath.<List<String>>read(objects, "$.objects[*].module")).containsOnly("pay");
        assertThat(JsonPath.<List<String>>read(objects, "$.objects[?(@.objectType == 'gl_journal')].label"))
                .allSatisfy(l -> assertThat(l).endsWith("-GL1"));
        String events = mvc.perform(get("/api/v1/core/audit/events").param("module", "pay")
                        .param("objectType", "gl_journal").param("objectId", gl.toString()).with(as(w.owner())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(events, "$.items[*].action")).contains("INSERT", "UPDATE");
        mvc.perform(get(run + "/audit-objects").with(as(w.otherLe()))).andExpect(status().isNotFound());
    }
}
