package vn.yourhrm.recruitment.planning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.recruitment.planning.PlanningWorld.BASE;
import static vn.yourhrm.recruitment.planning.PlanningWorld.as;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.core.api.CoreEvents.OrgUnitChanged;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Staffing plans end to end (BR-REC-001..006, P7, P11 rec.PLAN): lines with band-midpoint cost, pre-fill from People,
 * approval through Core, read-only approved versions, revisions that supersede, cost masking, data scope and the
 * remap flag on retired org units.
 */
class StaffingPlanIT extends IntegrationTest {

    @Autowired
    ApplicationEventPublisher events;

    ResultActions send(TestUser u, String method, String path, String json) throws Exception {
        var b = switch (method) {
            case "PUT" -> put(BASE + path);
            default -> post(BASE + path);
        };
        return mvc.perform(b.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json == null ? "{}" : json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    UUID createPlan(PlanningWorld w, String code) throws Exception {
        return UUID.fromString(JsonPath.read(body(send(w.planner(), "POST", "/staffing-plans", """
                {"legalEntityId":"%s","planCode":"%s","name":"Kế hoạch 2027","periodStart":"2027-01-01",
                 "periodEnd":"2027-12-31"}""".formatted(w.le(), code)).andExpect(status().isCreated())), "$.id"));
    }

    @Test
    void aPlanIsCostedFromTheBandApprovedInCoreAndRevisedAsANewVersion() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-plan");
        UUID plan = createPlan(w, "FY2027");
        UUID position = UUID.randomUUID();

        // band 20-30 M -> midpoint 25 M; 2 FTE; on-cost 20% -> 60 M / month, 720 M for 12 months
        UUID line = UUID.fromString(JsonPath.read(body(send(w.planner(), "POST", "/staffing-plans/" + plan + "/lines", """
                {"orgUnitId":"%s","positionId":"%s","gradeId":"%s","plannedHc":2,"plannedHires":1,"onCostRate":0.2}"""
                .formatted(w.unit().id(), position, w.grade()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.costBasis").value("BAND_MIDPOINT"))
                .andExpect(jsonPath("$.budgetCostMonth").value(60000000))
                .andExpect(jsonPath("$.budgetCostPeriod").value(720000000))), "$.id"));
        // a proposed position with a manual budget
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/lines", """
                {"orgUnitId":"%s","proposedPositionRef":"NEW-ANALYST","plannedHc":1,"budgetCostMonth":15000000}"""
                .formatted(w.unit2().id()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.costBasis").value("MANUAL"))
                .andExpect(jsonPath("$.budgetCostPeriod").value(180000000));
        // no band for an unknown grade: the planner must give the cost
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/lines", """
                {"orgUnitId":"%s","positionId":"%s","gradeId":"%s","plannedHc":1}"""
                .formatted(w.unit2().id(), UUID.randomUUID(), UUID.randomUUID()))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("band-not-found"));
        // the same cell twice
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/lines", """
                {"orgUnitId":"%s","positionId":"%s","plannedHc":1,"budgetCostMonth":1}"""
                .formatted(w.unit().id(), position))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("plan-line-exists"));

        // cost is P2: a viewer without rec.plan.cost_view sees the plan without amounts
        TestUser viewer = w.userWith(FIX, "TENANT", List.of(), RecruitmentPermissions.PLAN_VIEW);
        mvc.perform(get(BASE + "/staffing-plans/" + plan).with(as(viewer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.costVisible").value(false))
                .andExpect(jsonPath("$.lines[0].budgetCostMonth").doesNotExist())
                .andExpect(jsonPath("$.totalPlannedHc").value(3));

        // submit -> Core rec.PLAN -> HR admin of the legal entity approves
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/submit", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        assertThat(ADMIN.queryForObject("select process_type_code from core.workflow_instance where subject_id = ?",
                String.class, plan)).isEqualTo("rec.PLAN");
        PlanningWorld.decide(mvc, ADMIN, w.hrAdmin(), plan, "APPROVE");
        assertThat(ADMIN.queryForObject("select status from rec.staffing_plan where id = ?", String.class, plan))
                .isEqualTo("APPROVED");
        // P7: approved FTE handed to Core through the event, lines wait for the Core position API
        Map<String, Object> ev = ADMIN.queryForMap("""
                select event_type, payload::text as payload from rec.outbox_event where aggregate_id = ?""", plan);
        assertThat(ev.get("event_type")).isEqualTo("rec.StaffingPlanApproved");
        assertThat((String) ev.get("payload")).contains("\"planCode\": \"FY2027\"").doesNotContain("budget");
        assertThat(ADMIN.queryForList("select distinct core_sync_status from rec.staffing_plan_line "
                + "where staffing_plan_id = ?", String.class, plan)).containsExactly("PENDING");

        // approved = read-only
        send(w.planner(), "PUT", "/staffing-plans/" + plan + "/lines/" + line, "{\"plannedHc\":5}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("plan-read-only"));
        // a revision needs a reason, then copies the lines into version 2
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/revise", "{}")
                .andExpect(status().isUnprocessableContent());
        UUID v2 = UUID.fromString(JsonPath.read(body(send(w.planner(), "POST", "/staffing-plans/" + plan + "/revise",
                "{\"changeReason\":\"Mở rộng kinh doanh\"}").andExpect(status().isCreated())
                .andExpect(jsonPath("$.planVersion").value(2)).andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.lines.length()").value(2))), "$.id"));
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/revise", "{\"changeReason\":\"x\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("plan-revision-open"));
        UUID v2Line = ADMIN.queryForObject("""
                select id from rec.staffing_plan_line where staffing_plan_id = ? and position_id = ?""",
                UUID.class, v2, position);
        send(w.planner(), "PUT", "/staffing-plans/" + v2 + "/lines/" + v2Line, "{\"plannedHc\":3}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.plannedFte").value(3))
                .andExpect(jsonPath("$.budgetCostMonth").value(90000000));
        send(w.planner(), "POST", "/staffing-plans/" + v2 + "/submit", null).andExpect(status().isOk());
        PlanningWorld.decide(mvc, ADMIN, w.hrAdmin(), v2, "APPROVE");
        assertThat(ADMIN.queryForList("select status from rec.staffing_plan where plan_code = 'FY2027' "
                + "and tenant_id = ? order by plan_version", String.class, w.tenant()))
                .containsExactly("SUPERSEDED", "APPROVED");
        mvc.perform(get(BASE + "/staffing-plans/" + v2 + "/versions").with(as(w.planner())))
                .andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void preFillReadsActualHeadcountFromPeopleAndActualsShowVariance() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-prefill");
        PeopleFixtures people = new PeopleFixtures(ADMIN, FIX);
        people.employee(w.tenant(), w.le(), w.unit(), "Nguyễn", "An", LocalDate.parse("2025-03-01"));
        people.employee(w.tenant(), w.le(), w.unit(), "Trần", "Bình", LocalDate.parse("2025-06-01"));
        UUID plan = createPlan(w, "FY2027");

        send(w.planner(), "POST", "/staffing-plans/" + plan + "/prefill", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.actualsAvailable").value(true))
                .andExpect(jsonPath("$.linesCreated").value(1));
        mvc.perform(get(BASE + "/staffing-plans/" + plan).with(as(w.planner())))
                .andExpect(jsonPath("$.lines[0].proposedPositionRef").value("UNPOSITIONED"))
                .andExpect(jsonPath("$.lines[0].actualHcAtStart").value(2))
                .andExpect(jsonPath("$.lines[0].plannedHc").value(2));
        UUID line = ADMIN.queryForObject("select id from rec.staffing_plan_line where staffing_plan_id = ?",
                UUID.class, plan);
        send(w.planner(), "PUT", "/staffing-plans/" + plan + "/lines/" + line,
                "{\"plannedHc\":4,\"budgetCostMonth\":80000000}").andExpect(status().isOk());

        mvc.perform(get(BASE + "/staffing-plans/" + plan + "/actuals").with(as(w.planner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.actualsAvailable").value(true))
                .andExpect(jsonPath("$.total.budgetHc").value(4))
                .andExpect(jsonPath("$.total.actualHc").value(2))
                .andExpect(jsonPath("$.total.variance").value(2))
                .andExpect(jsonPath("$.orgUnits[0].orgUnitCode").value("SALES"))
                .andExpect(jsonPath("$.lines[0].figures.budgetCostPeriod").value(960000000));
    }

    @Test
    void linesOnAClosedOrgUnitMustBeRemappedBeforeApprovalAndScopeIsEnforced() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-remap");
        UUID plan = createPlan(w, "FY2027");
        UUID line = UUID.fromString(JsonPath.read(body(send(w.planner(), "POST", "/staffing-plans/" + plan + "/lines",
                """
                {"orgUnitId":"%s","proposedPositionRef":"P1","plannedHc":1,"budgetCostMonth":1000}"""
                        .formatted(w.unit().id())).andExpect(status().isCreated())), "$.id"));

        TenantContext ctx = new TenantContext(w.tenant(), w.planner().userId(), w.planner().identityId().toString(),
                "it", "vi");
        TenantContext.runWith(ctx, () -> events.publishEvent(new OrgUnitChanged(w.tenant(), w.unit().id(), "CLOSED",
                LocalDate.parse("2027-01-01"), Set.of())));
        assertThat(ADMIN.queryForObject("select remap_status from rec.staffing_plan_line where id = ?", String.class,
                line)).isEqualTo("ORG_UNIT_RETIRED");
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/submit", null)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("plan-lines-need-remap"));
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/lines/" + line + "/confirm-remap", null)
                .andExpect(status().isUnprocessableContent());
        send(w.planner(), "PUT", "/staffing-plans/" + plan + "/lines/" + line,
                "{\"orgUnitId\":\"%s\"}".formatted(w.unit2().id()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.remapStatus").value("REMAPPED"));
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/submit", null).andExpect(status().isOk());

        // data scope: a planner of another legal entity neither sees nor creates plans of this one
        TestUser other = w.userWith(FIX, "LEGAL_ENTITY", List.of(UUID.randomUUID()), RecruitmentPermissions.PLAN_VIEW,
                RecruitmentPermissions.PLAN_UPDATE);
        mvc.perform(get(BASE + "/staffing-plans/" + plan).with(as(other))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/staffing-plans").with(as(other))).andExpect(jsonPath("$.length()").value(0));
        send(other, "POST", "/staffing-plans", """
                {"legalEntityId":"%s","planCode":"X","name":"X","periodStart":"2027-01-01","periodEnd":"2027-12-31"}"""
                .formatted(w.le())).andExpect(status().isForbidden());
    }

    @Test
    void aPlanWarnsWhileTheEmployerOnCostRateIsZero() throws Exception {
        // D-rec-dev1-04: the default rec.plan_on_cost_rate is 0 -> warning on the plan (detail and list)
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-oncost");
        UUID plan = createPlan(w, "FY2027");
        UUID zero = UUID.fromString(JsonPath.read(body(send(w.planner(), "POST", "/staffing-plans/" + plan + "/lines",
                """
                {"orgUnitId":"%s","proposedPositionRef":"P1","plannedHc":1,"budgetCostMonth":1000}"""
                        .formatted(w.unit().id())).andExpect(status().isCreated())), "$.id"));
        mvc.perform(get(BASE + "/staffing-plans/" + plan).with(as(w.planner()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings.length()").value(1))
                .andExpect(jsonPath("$.warnings[0].code").value("on-cost-rate-zero"))
                .andExpect(jsonPath("$.warnings[0].settingZero").value(true))
                .andExpect(jsonPath("$.warnings[0].lineIds[0]").value(zero.toString()));
        mvc.perform(get(BASE + "/staffing-plans").with(as(w.planner())))
                .andExpect(jsonPath("$[0].warnings[0].code").value("on-cost-rate-zero"));

        // the legal entity configures 21.5%: the setting warning goes, the old line still has 0 and is listed
        ADMIN.update("""
                insert into core.setting_value (tenant_id, setting_key, scope_level, legal_entity_id, value)
                values (?, 'rec.plan_on_cost_rate', 'LEGAL_ENTITY', ?, '0.215')""", w.tenant(), w.le());
        mvc.perform(get(BASE + "/staffing-plans/" + plan).with(as(w.planner())))
                .andExpect(jsonPath("$.warnings[0].settingZero").value(false))
                .andExpect(jsonPath("$.warnings[0].lineIds.length()").value(1));
        // fixing the line clears the warning; a new line takes the configured rate
        send(w.planner(), "PUT", "/staffing-plans/" + plan + "/lines/" + zero, "{\"onCostRate\":0.215}")
                .andExpect(status().isOk());
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/lines", """
                {"orgUnitId":"%s","proposedPositionRef":"P2","plannedHc":1,"budgetCostMonth":1000}"""
                .formatted(w.unit2().id())).andExpect(status().isCreated())
                .andExpect(jsonPath("$.onCostRate").value(0.215));
        mvc.perform(get(BASE + "/staffing-plans/" + plan).with(as(w.planner())))
                .andExpect(jsonPath("$.warnings.length()").value(0));
    }
}
