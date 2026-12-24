package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.core.api.ImportType.ImportContext;
import vn.yourhrm.core.api.ImportType.ImportRow;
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

    @Autowired
    List<ImportType> importTypes;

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
        // PAY-P2-07: projects are the customer's ERP project codes
        String p1 = "PRJ-001";
        String p2 = "DA 2027/02";

        // A: 60 % to cost centre 1, 40 % to cost centre 2 / project 1
        postJson(ca, "/api/v1/payroll/cost-allocation-rules", """
                {"legalEntityId":"%s","employmentId":"%s","basis":"PERCENT","validFrom":"2027-01-01",
                 "splits":[{"costCentreId":"%s","pct":60},{"costCentreId":"%s","projectCode":"%s","pct":40}]}"""
                .formatted(w.le(), a, cc1, cc2, p1)).andExpect(status().isCreated());
        postJson(ca, "/api/v1/payroll/cost-allocation-rules", """
                {"legalEntityId":"%s","employmentId":"%s","basis":"PERCENT","validFrom":"2027-06-01",
                 "splits":[{"costCentreId":"%s","pct":60},{"costCentreId":"%s","pct":30}]}"""
                .formatted(w.le(), a, cc1, cc2)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("splits-not-100"));
        postJson(ca, "/api/v1/payroll/cost-allocation-rules", """
                {"legalEntityId":"%s","employmentId":"%s","basis":"PERCENT","validFrom":"2027-06-01",
                 "splits":[{"projectCode":"PRJ;001","pct":100}]}"""
                .formatted(w.le(), a)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-project-code"));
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
                                  {"employmentId":"%s","projectCode":"%s","hours":30},
                                  {"employmentId":"%s","costCentreId":"%s","projectCode":"%s","hours":10}]}"""
                                .formatted(b, p1, b, cc2, p2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.hours == 30)].projectCode").value(p1));
        mvc.perform(put("/api/v1/payroll/cost-allocation-hours").with(as(ca)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"periodMonth":"2027-01-01",
                                 "rows":[{"employmentId":"%s","projectCode":"%s","hours":1}]}"""
                                .formatted(b, "P".repeat(51))))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-project-code"));
        importHours(w, ca, b);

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
                + " && @.costCentreId == '" + cc2 + "')].projectCode"))
                .containsExactlyInAnyOrder(p1, p2); // A's 40 % and B's project-2 hours
        UUID journal = UUID.fromString(JsonPath.read(gen, "$.journal.id"));
        String csv = mvc.perform(get("/api/v1/payroll/gl-journals/" + journal + "/file").with(as(ca)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv.lines().findFirst().orElseThrow()).endsWith(",description,project_code");
        assertThat(csv).contains(",PRJ-001\r\n").contains(",DA 2027/02\r\n");
        // exported: the allocation is frozen
        postJson(ca, "/api/v1/payroll/runs/" + w.run() + "/cost-allocation", "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("gl-journal-exported"));
        mvc.perform(get("/api/v1/payroll/runs/" + w.run() + "/cost-allocation").with(as(ca)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allocated").value(55575000));
    }

    /**
     * PAY-P2-07: the Excel import type {@code PAY_PROJECT_HOURS} checks a row like the grid, replaces the same
     * employee x month x project (UPDATED) or adds one (CREATED, source IMPORT), and its rollback removes what it
     * created. B's January hours stay 30 h on PRJ-001; a February row is added and rolled back.
     */
    private void importHours(World w, TestUser ca, UUID b) throws Exception {
        ImportType type = importTypes.stream().filter(t -> "PAY_PROJECT_HOURS".equals(t.definition().code()))
                .findFirst().orElseThrow();
        ImportContext ctx = new ImportContext(w.tenant(), Ids.newId(), "PAY_PROJECT_HOURS", "NORMAL", w.le(), null,
                Set.of());
        String no = w.emps().get(1).no();
        Map<String, Object> jan = new HashMap<>(Map.of("employee_no", no, "period_month", LocalDate.of(2027, 1, 1),
                "project_code", "PRJ-001", "hours", new BigDecimal("30")));
        Map<String, Object> feb = new HashMap<>(jan);
        feb.put("period_month", LocalDate.of(2027, 2, 1));
        feb.put("hours", new BigDecimal("12.5"));
        Map<String, Object> bad = new HashMap<>(jan);
        bad.put("employee_no", "NOPE-1");

        assertThat(SimulationIT.in(ca, () -> type.validate(ctx, new ImportRow(1, "k1", null, jan)))).isEmpty();
        assertThat(SimulationIT.in(ca, () -> type.validate(ctx, new ImportRow(2, "k2", null, bad))))
                .extracting(ImportType.RowMessage::code).containsExactly("employment-not-found");
        ImportType.CommitResult u = SimulationIT.in(ca, () -> type.commit(ctx, new ImportRow(1, "k1", null, jan)));
        ImportType.CommitResult c = SimulationIT.in(ca, () -> type.commit(ctx, new ImportRow(3, "k3", null, feb)));
        assertThat(u.action()).isEqualTo("UPDATED");
        assertThat(c.action()).isEqualTo("CREATED");
        assertThat(ADMIN.queryForObject("select source from pay.cost_allocation_hours where id = ?", String.class,
                c.targetId())).isEqualTo("IMPORT");
        SimulationIT.in(ca, () -> {
            type.undo(ctx, List.of(new ImportType.CommittedRow(1, "k1", jan, u.targetEntity(), u.targetId(),
                    u.action()), new ImportType.CommittedRow(3, "k3", feb, c.targetEntity(), c.targetId(),
                    c.action())));
            return null;
        });
        assertThat(ADMIN.queryForObject("select count(*) from pay.cost_allocation_hours where tenant_id = ?",
                Integer.class, w.tenant())).isEqualTo(2);
    }
}
