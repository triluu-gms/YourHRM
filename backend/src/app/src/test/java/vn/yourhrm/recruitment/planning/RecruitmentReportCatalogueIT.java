package vn.yourhrm.recruitment.planning;

import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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

/**
 * D-rec-dev1-18: the Recruitment reports in the SaaS report catalogue (BR-SAAS-046): R-01 / R-02 with typed columns,
 * the pipeline, selection and hiring reports (R-03..R-13) through their services in the long layout; preview, export,
 * permission and the PAY masking of the plan cost.
 */
class RecruitmentReportCatalogueIT extends IntegrationTest {

    static final String REPORTS = "/api/v1/saas/reports/";
    static final List<String> CODES = List.of("rec.plan_vs_actual", "rec.requisition_ageing", "rec.funnel",
            "rec.time_to_fill", "rec.rejection_reasons", "rec.offer_analytics", "rec.interviewer_activity",
            "rec.source_effectiveness", "rec.recruitment_cost", "rec.referrals", "rec.diversity",
            "rec.privacy_compliance", "rec.quality_of_hire");

    ResultActions post(TestUser u, String path, String json) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json == null ? "{}" : json));
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id"));
    }

    @Test
    void recruitmentReportsAreInTheSaasCatalogueAndRunThroughTheirServices() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-rpt-cat");
        UUID plan = id(post(w.planner(), BASE + "/staffing-plans", """
                {"legalEntityId":"%s","planCode":"FY2027","name":"Kế hoạch 2027","periodStart":"2027-01-01",
                 "periodEnd":"2027-12-31"}""".formatted(w.le())).andExpect(status().isCreated()));
        post(w.planner(), BASE + "/staffing-plans/" + plan + "/lines", """
                {"orgUnitId":"%s","proposedPositionRef":"KE-TOAN","plannedHc":2,"budgetCostMonth":1000}"""
                .formatted(w.unit().id())).andExpect(status().isCreated());
        UUID req = id(post(w.planner(), BASE + "/requisitions", """
                {"legalEntityId":"%s","orgUnitId":"%s","positionId":"%s","gradeId":"%s","vacancies":1,
                 "reason":"NEW","targetStartDate":"2027-03-01"}"""
                .formatted(w.le(), w.unit().id(), UUID.randomUUID(), w.grade())).andExpect(status().isCreated()));
        post(w.planner(), BASE + "/requisitions/" + req + "/submit", null).andExpect(status().isOk());
        PlanningWorld.decide(mvc, ADMIN, w.manager(), req, "APPROVE");

        TestUser reporter = w.userWith(FIX, "TENANT", List.of(), "saas.report.view", "saas.report.export",
                RecruitmentPermissions.PLANNING_REPORT_VIEW, RecruitmentPermissions.PLAN_COST_VIEW,
                RecruitmentPermissions.PIPELINE_REPORT_VIEW, RecruitmentPermissions.SELECTION_REPORT_VIEW,
                RecruitmentPermissions.HIRING_REPORT_VIEW, RecruitmentPermissions.COST_VIEW,
                RecruitmentPermissions.PRIVACY_VIEW);
        mvc.perform(get("/api/v1/saas/reports").param("module", "rec").with(as(reporter)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].module").value("rec"))
                .andExpect(jsonPath("$[0].reports[*].code").value(hasItems(CODES.toArray(String[]::new))));

        // R-01: one row per line, per org unit and the total; the cost is PAY-classified
        mvc.perform(get(REPORTS + "rec.plan_vs_actual").with(as(reporter))).andExpect(status().isOk())
                .andExpect(jsonPath("$.columns[13].sensitivity").value("PAY"));
        post(reporter, REPORTS + "rec.plan_vs_actual/preview", "{\"parameters\":{\"planId\":\"" + plan + "\"}}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.rows[0][0]").value("LINE"))
                .andExpect(jsonPath("$.rows[0][3]").value("KE-TOAN"))
                .andExpect(jsonPath("$.rows[0][5]").value("2"))
                .andExpect(jsonPath("$.rows[2][0]").value("TOTAL"))
                .andExpect(jsonPath("$.rows[2][13]").value(startsWith("12000")));
        post(reporter, REPORTS + "rec.plan_vs_actual/preview", "{}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("plan-or-legal-entity-required"));
        // without rec.plan.cost_view the cost cell stays empty
        TestUser noCost = w.userWith(FIX, "TENANT", List.of(), "saas.report.view",
                RecruitmentPermissions.PLANNING_REPORT_VIEW);
        post(noCost, REPORTS + "rec.plan_vs_actual/preview", "{\"parameters\":{\"planId\":\"" + plan + "\"}}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows[2][13]").value(""));
        // and a user without the planning report permission does not see R-01 at all
        mvc.perform(get(REPORTS + "rec.plan_vs_actual").with(as(w.userWith(FIX, "TENANT", List.of(),
                "saas.report.view", RecruitmentPermissions.HIRING_REPORT_VIEW)))).andExpect(status().isNotFound());

        // R-02: the requisition with its approval cycle, also as a file
        post(reporter, REPORTS + "rec.requisition_ageing/preview", "{\"parameters\":{\"legalEntityId\":\"" + w.le()
                + "\"}}").andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0][0]").value(startsWith("REQ")))
                .andExpect(jsonPath("$.rows[0][3]").value("APPROVED"));
        post(reporter, REPORTS + "rec.requisition_ageing/export", "{\"format\":\"xlsx\"}")
                .andExpect(status().isOk()).andExpect(header().string("X-Row-Count", "1"));

        // R-03..R-13 run through the other slices' services
        for (String code : CODES.subList(2, CODES.size())) {
            post(reporter, REPORTS + code + "/preview",
                    "{\"parameters\":{\"from\":\"2026-01-01\",\"to\":\"2027-12-31\"}}").andExpect(status().isOk());
        }
        post(reporter, REPORTS + "rec.funnel/preview", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0][0]").value("SUMMARY"))
                .andExpect(jsonPath("$.rows[0][2]").value("applications"));
        post(reporter, REPORTS + "rec.funnel/preview", "{\"parameters\":{\"from\":\"2027-01-02\",\"to\":\"2027-01-01\"}}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-period"));
    }
}
