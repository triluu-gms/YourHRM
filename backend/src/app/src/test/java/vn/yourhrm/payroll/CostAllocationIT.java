package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-PAY-114 (Phase 2): the employee cost of an approved run (gross + employer contributions + KPCĐ) is allocated by
 * an employment's PERCENT rule, the legal entity's PROJECT_TIME rule with the month's project hours, or the default
 * cost centre when there are no hours; the GL journal then posts each cost line per share, still balanced.
 */
class CostAllocationIT extends PayoutTestBase {

    @Test
    void anApprovedRunIsAllocatedAndTheGlPostsTheShares() throws Exception {
        World w = world("pay-cost-alloc");
        UUID role = FIX.role(w.tenant(), "PAY_COSTALLOC", false, PayrollPermissions.COSTALLOC_VIEW,
                PayrollPermissions.COSTALLOC_UPDATE, PayrollPermissions.GL_VIEW, PayrollPermissions.GL_UPDATE,
                PayrollPermissions.GL_EXPORT, PayrollPermissions.RUN_VIEW);
        TestUser ca = FIX.user(w.tenant(), "costalloc-" + w.suffix() + "@test.local");
        FIX.assign(ca, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID a = w.emps().get(0).employee().employmentId();
        UUID b = w.emps().get(1).employee().employmentId();
        UUID c = w.emps().get(2).employee().employmentId();
        UUID cc1 = Ids.newId();
        UUID cc2 = Ids.newId();
        UUID p1 = Ids.newId();
        UUID p2 = Ids.newId();

        // A: 60 % to cost centre 1, 40 % to cost centre 2 / project 1
        postJson(ca, "/api/v1/payroll/cost-allocation-rules", """
                {"legalEntityId":"%s","employmentId":"%s","basis":"PERCENT","validFrom":"2027-01-01",
                 "splits":[{"costCentreId":"%s","pct":60},{"costCentreId":"%s","projectId":"%s","pct":40}]}"""
                .formatted(w.le(), a, cc1, cc2, p1)).andExpect(status().isCreated());
        postJson(ca, "/api/v1/payroll/cost-allocation-rules", """
                {"legalEntityId":"%s","employmentId":"%s","basis":"PERCENT","validFrom":"2027-06-01",
                 "splits":[{"costCentreId":"%s","pct":60},{"costCentreId":"%s","pct":30}]}"""
                .formatted(w.le(), a, cc1, cc2)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("splits-not-100"));
        postJson(ca, "/api/v1/payroll/cost-allocation-rules", """
                {"legalEntityId":"%s","employmentId":"%s","basis":"PERCENT","validFrom":"2027-01-15",
                 "splits":[{"costCentreId":"%s","pct":100}]}"""
                .formatted(w.le(), a, cc1)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("cost-allocation-rule-overlap"));
        // everyone else of the legal entity: by project time
        postJson(ca, "/api/v1/payroll/cost-allocation-rules", """
                {"legalEntityId":"%s","basis":"PROJECT_TIME","validFrom":"2027-01-01"}""".formatted(w.le()))
                .andExpect(status().isCreated());
        // B worked 30 h on project 1 and 10 h on project 2 (cost centre 2); C has no hours
        mvc.perform(put("/api/v1/payroll/cost-allocation-hours").with(as(ca)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"periodMonth":"2027-01-01","rows":[
                                  {"employmentId":"%s","projectId":"%s","hours":30},
                                  {"employmentId":"%s","costCentreId":"%s","projectId":"%s","hours":10}]}"""
                                .formatted(b, p1, b, cc2, p2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));

        postJson(w.otherLe(), "/api/v1/payroll/runs/" + w.run() + "/cost-allocation", "")
                .andExpect(status().isForbidden());
        String alloc = postJson(ca, "/api/v1/payroll/runs/" + w.run() + "/cost-allocation", "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employees").value(3))
                // 24,700,000 + 18,525,000 + 12,350,000
                .andExpect(jsonPath("$.totalCost").value(55575000))
                .andExpect(jsonPath("$.allocated").value(55575000))
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<Number>>read(alloc, "$.items[?(@.employmentId == '" + a + "')].shares[*].amount"))
                .extracting(Number::longValue).containsExactly(14820000L, 9880000L);
        assertThat(JsonPath.<List<Number>>read(alloc, "$.items[?(@.employmentId == '" + b + "')].shares[*].amount"))
                .extracting(Number::longValue).containsExactly(13893750L, 4631250L);
        assertThat(JsonPath.<List<String>>read(alloc, "$.items[?(@.employmentId == '" + c + "')].shares[*].basis"))
                .containsExactly("DEFAULT_ASSIGNMENT");
        assertThat(JsonPath.<List<String>>read(alloc, "$.items[?(@.employmentId == '" + c + "')].note"))
                .containsExactly("no-project-hours");
        // allocated again: replaced, not added
        postJson(ca, "/api/v1/payroll/runs/" + w.run() + "/cost-allocation", "").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select count(*) from pay.cost_allocation where run_id = ?", Integer.class,
                w.run())).isEqualTo(5);

        // the GL journal posts the shares and stays balanced (same totals as without allocation)
        for (String[] m : List.of(new String[] {"BASE_SALARY", "642", "334"}, new String[] {"SI_EE", "334", "3383"},
                new String[] {"PIT", "334", "3335"}, new String[] {"SI_ER", "642", "3383"},
                new String[] {"TU_ER", "642", "3382"}, new String[] {"NET_PAY", "334", "112"})) {
            postJson(ca, "/api/v1/payroll/gl-mappings", """
                    {"legalEntityId":"%s","componentCode":"%s","debitAccount":"%s","creditAccount":"%s",
                     "validFrom":"2027-01-01"}""".formatted(w.le(), m[0], m[1], m[2])).andExpect(status().isCreated());
        }
        String gen = postJson(ca, "/api/v1/payroll/runs/" + w.run() + "/gl-journals", "{}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.journal.totalDebit").value(100575000))
                .andExpect(jsonPath("$.journal.totalCredit").value(100575000))
                .andReturn().getResponse().getContentAsString();
        // A's base salary 20,000,000: 12,000,000 on cost centre 1, 8,000,000 on cost centre 2 / project 1
        assertThat(JsonPath.<List<Number>>read(gen, "$.lines[?(@.debit > 0 && @.componentCode == 'BASE_SALARY'"
                + " && @.costCentreId == '" + cc1 + "')].debit")).extracting(Number::longValue)
                .containsExactly(12000000L);
        assertThat(JsonPath.<List<String>>read(gen, "$.lines[?(@.debit > 0 && @.componentCode == 'BASE_SALARY'"
                + " && @.costCentreId == '" + cc2 + "')].projectId"))
                .containsExactlyInAnyOrder(p1.toString(), p2.toString()); // A's 40 % and B's project-2 hours
        UUID journal = UUID.fromString(JsonPath.read(gen, "$.journal.id"));
        String csv = mvc.perform(get("/api/v1/payroll/gl-journals/" + journal + "/file").with(as(ca)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv.lines().findFirst().orElseThrow()).endsWith(",description,project_id");
        // exported: the allocation is frozen
        postJson(ca, "/api/v1/payroll/runs/" + w.run() + "/cost-allocation", "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("gl-journal-exported"));
        mvc.perform(get("/api/v1/payroll/runs/" + w.run() + "/cost-allocation").with(as(ca)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allocated").value(55575000));
    }
}
