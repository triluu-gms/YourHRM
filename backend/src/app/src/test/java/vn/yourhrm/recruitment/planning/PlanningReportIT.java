package vn.yourhrm.recruitment.planning;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.recruitment.planning.PlanningWorld.BASE;
import static vn.yourhrm.recruitment.planning.PlanningWorld.as;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/** R-01 headcount plan vs actual and R-02 requisition status and ageing (data scope, cost masking). */
class PlanningReportIT extends IntegrationTest {

    ResultActions send(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(u)).contentType(MediaType.APPLICATION_JSON)
                .content(json == null ? "{}" : json));
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id"));
    }

    UUID requisition(PlanningWorld w, UUID unit, UUID position, int vacancies) throws Exception {
        return id(send(w.planner(), "/requisitions", """
                {"legalEntityId":"%s","orgUnitId":"%s","positionId":"%s","gradeId":"%s","vacancies":%d,
                 "reason":"NEW","targetStartDate":"2027-03-01"}""".formatted(w.le(), unit, position, w.grade(),
                vacancies)).andExpect(status().isCreated()));
    }

    @Test
    void requisitionAgeingAndPlanVsActual() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-rpt");
        UUID position = UUID.randomUUID();
        UUID plan = id(send(w.planner(), "/staffing-plans", """
                {"legalEntityId":"%s","planCode":"FY2027","name":"KH 2027","periodStart":"2027-01-01",
                 "periodEnd":"2027-12-31"}""".formatted(w.le())).andExpect(status().isCreated()));
        send(w.planner(), "/staffing-plans/" + plan + "/lines", """
                {"orgUnitId":"%s","positionId":"%s","gradeId":"%s","plannedHc":3}"""
                .formatted(w.unit().id(), position, w.grade())).andExpect(status().isCreated());
        send(w.planner(), "/staffing-plans/" + plan + "/submit", null).andExpect(status().isOk());
        PlanningWorld.decide(mvc, ADMIN, w.hrAdmin(), plan, "APPROVE");

        UUID draft = requisition(w, w.unit().id(), UUID.randomUUID(), 1);
        UUID approved = requisition(w, w.unit().id(), position, 2);
        send(w.planner(), "/requisitions/" + approved + "/submit", null).andExpect(status().isOk());
        PlanningWorld.decide(mvc, ADMIN, w.manager(), approved, "APPROVE");
        UUID cancelled = requisition(w, w.unit2().id(), UUID.randomUUID(), 1);
        send(w.planner(), "/requisitions/" + cancelled + "/cancel", "{\"reasonCode\":\"DUPLICATE\"}")
                .andExpect(status().isOk());
        // age the approved one: created 75 days ago, submitted 70, approved 66.5 days ago (3.5 days cycle)
        ADMIN.update("""
                update rec.requisition set created_at = now() - interval '75 days',
                       submitted_at = now() - interval '70 days', approved_at = now() - interval '66 days 12 hours'
                 where id = ?""", approved);

        TestUser reporter = w.userWith(FIX, "TENANT", List.of(), RecruitmentPermissions.PLANNING_REPORT_VIEW);
        mvc.perform(get(BASE + "/reports/requisition-ageing").with(as(reporter))).andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.byStatus.DRAFT").value(1)).andExpect(jsonPath("$.byStatus.APPROVED").value(1))
                .andExpect(jsonPath("$.byAgeing['61-90']").value(1)).andExpect(jsonPath("$.byAgeing['0-30']").value(1))
                .andExpect(jsonPath("$.averageApprovalCycleDays").value(3.5))
                .andExpect(jsonPath("$.openVacancies").value(3))
                .andExpect(jsonPath("$.rows[0].id").value(approved.toString()))
                .andExpect(jsonPath("$.rows[0].daysOpen").value(75))
                .andExpect(jsonPath("$.rows[0].orgUnitName").isNotEmpty());
        mvc.perform(get(BASE + "/reports/requisition-ageing").param("includeClosed", "true").with(as(reporter)))
                .andExpect(jsonPath("$.rows.length()").value(3)).andExpect(jsonPath("$.byStatus.CANCELLED").value(1));
        mvc.perform(get(BASE + "/reports/requisition-ageing").param("status", "DRAFT").with(as(reporter)))
                .andExpect(jsonPath("$.rows.length()").value(1)).andExpect(jsonPath("$.rows[0].id").value(draft.toString()));
        // scoped to the other unit: only its (cancelled) requisition, which is closed
        TestUser opsReporter = w.userWith(FIX, "ORG_UNIT", List.of(w.unit2().id()),
                RecruitmentPermissions.PLANNING_REPORT_VIEW);
        mvc.perform(get(BASE + "/reports/requisition-ageing").param("includeClosed", "true").with(as(opsReporter)))
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].id").value(cancelled.toString()));

        // R-01 by legal entity and date: the approved plan, open vacancies from the approved requisition, no cost
        mvc.perform(get(BASE + "/reports/plan-vs-actual").param("legalEntityId", w.le().toString())
                        .param("date", "2027-03-01").with(as(reporter))).andExpect(status().isOk())
                .andExpect(jsonPath("$.planId").value(plan.toString()))
                .andExpect(jsonPath("$.total.budgetHc").value(3)).andExpect(jsonPath("$.total.openVacancies").value(2))
                .andExpect(jsonPath("$.costVisible").value(false))
                .andExpect(jsonPath("$.total.budgetCostPeriod").doesNotExist());
        mvc.perform(get(BASE + "/reports/plan-vs-actual").param("legalEntityId", w.le().toString())
                        .param("date", "2026-06-01").with(as(reporter))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/reports/plan-vs-actual").with(as(reporter)))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(get(BASE + "/reports/requisition-ageing").with(as(w.manager()))).andExpect(status().isForbidden());
    }
}
