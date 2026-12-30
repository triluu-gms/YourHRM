package vn.yourhrm.recruitment.planning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.requisition.RequisitionVacancies;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Requisitions end to end (BR-REC-007..011, P6, P8, P11 rec.REQUISITION): plan classification, band check with the
 * out-of-band justification, data scope, compensation masking, approval / return in Core, hold / resume / close and
 * the vacancy counters the offer and hire slices use.
 */
class RequisitionIT extends IntegrationTest {

    @Autowired
    RequisitionVacancies vacancies;

    ResultActions send(TestUser u, String method, String path, String json) throws Exception {
        var b = "PUT".equals(method) ? put(BASE + path) : post(BASE + path);
        return mvc.perform(b.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json == null ? "{}" : json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    /** An approved FY2027 plan with one line: unit × position, planned HC 2. */
    UUID approvedPlan(PlanningWorld w, UUID position) throws Exception {
        UUID plan = UUID.fromString(JsonPath.read(body(send(w.planner(), "POST", "/staffing-plans", """
                {"legalEntityId":"%s","planCode":"FY2027","name":"KH 2027","periodStart":"2027-01-01",
                 "periodEnd":"2027-12-31"}""".formatted(w.le())).andExpect(status().isCreated())), "$.id"));
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/lines", """
                {"orgUnitId":"%s","positionId":"%s","gradeId":"%s","plannedHc":2}"""
                .formatted(w.unit().id(), position, w.grade())).andExpect(status().isCreated());
        send(w.planner(), "POST", "/staffing-plans/" + plan + "/submit", null).andExpect(status().isOk());
        PlanningWorld.decide(mvc, ADMIN, w.hrAdmin(), plan, "APPROVE");
        return plan;
    }

    String requisition(PlanningWorld w, UUID position, int vacancies, String extra) {
        return """
                {"legalEntityId":"%s","orgUnitId":"%s","positionId":"%s","gradeId":"%s","vacancies":%d,
                 "reason":"NEW","targetStartDate":"2027-03-01","hiringTeam":[{"userAccountId":"%s","role":"HIRING_MANAGER"}]%s}"""
                .formatted(w.le(), w.unit().id(), position, w.grade(), vacancies, w.manager().userId(),
                        extra.isEmpty() ? "" : "," + extra);
    }

    UUID create(PlanningWorld w, String json, String expectedClass) throws Exception {
        return UUID.fromString(JsonPath.read(body(send(w.planner(), "POST", "/requisitions", json)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.classification").value(expectedClass))), "$.id"));
    }

    static String reqStatus(UUID id) {
        return ADMIN.queryForObject("select status from rec.requisition where id = ?", String.class, id);
    }

    static List<String> events(UUID id) {
        return ADMIN.queryForList("""
                select payload->>'change' from rec.outbox_event where aggregate_id = ? order by occurred_at, id""",
                String.class, id);
    }

    @Test
    void requisitionsAreClassifiedAgainstThePlanAndApprovedInCore() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-req");
        UUID position = UUID.randomUUID();
        approvedPlan(w, position);
        // one employee already holds the position: available = 2 - 1 = 1
        PeopleFixtures people = new PeopleFixtures(ADMIN, FIX);
        UUID person = people.person(w.tenant(), "Lê", "Cường", LocalDate.parse("1990-01-01"));
        UUID employment = people.employment(w.tenant(), person, w.le(), "E-POS1", LocalDate.parse("2025-01-01"),
                "ACTIVE");
        ADMIN.update("""
                insert into hr.assignment (tenant_id, id, assignment_key, employment_id, assignment_type,
                       legal_entity_id, paying_legal_entity_id, org_unit_id, position_id, action_code, valid_from)
                values (?, ?, ?, ?, 'PRIMARY', ?, ?, ?, ?, 'HIRE', date '2025-01-01')""",
                w.tenant(), UUID.randomUUID(), UUID.randomUUID(), employment, w.le(), w.le(), w.unit().id(),
                position);

        mvc.perform(get(BASE + "/requisitions/plan-check").with(as(w.planner()))
                        .param("legalEntityId", w.le().toString()).param("orgUnitId", w.unit().id().toString())
                        .param("positionId", position.toString()).param("vacancies", "1")
                        .param("targetStartDate", "2027-03-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.classification").value("WITHIN_PLAN"))
                .andExpect(jsonPath("$.plannedHc").value(2)).andExpect(jsonPath("$.actualHc").value(1))
                .andExpect(jsonPath("$.available").value(1));

        UUID within = create(w, requisition(w, position, 1, ""), "WITHIN_PLAN");
        send(w.planner(), "POST", "/requisitions/" + within + "/submit", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        // the pending one uses the last free slot: the next is over plan; another position is unplanned
        create(w, requisition(w, position, 1, ""), "OVER_PLAN");
        UUID unplanned = create(w, requisition(w, UUID.randomUUID(), 1, ""), "UNPLANNED");
        assertThat(ADMIN.queryForObject("select staffing_plan_line_id from rec.requisition where id = ?", UUID.class,
                unplanned)).isNull();
        assertThat(ADMIN.queryForObject("select code from rec.requisition where id = ?", String.class, within))
                .startsWith("REQ-2");

        assertThat(ADMIN.queryForObject("select process_type_code from core.workflow_instance where subject_id = ?",
                String.class, within)).isEqualTo("rec.REQUISITION");
        // the line manager returns it, the requester changes and resubmits, then it is approved
        mvc.perform(post("/api/v1/core/workflow/tasks/" + ADMIN.queryForObject("""
                        select t.id from core.workflow_task t join core.workflow_instance i
                          on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                         where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, within) + "/actions")
                        .with(as(w.manager())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"RETURN\",\"comment\":\"Bổ sung JD\"}"))
                .andExpect(status().isNoContent());
        assertThat(reqStatus(within)).isEqualTo("RETURNED");
        send(w.planner(), "PUT", "/requisitions/" + within, "{\"jdText\":\"Mô tả công việc\"}")
                .andExpect(status().isOk());
        send(w.planner(), "POST", "/requisitions/" + within + "/submit", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        PlanningWorld.decide(mvc, ADMIN, w.manager(), within, "APPROVE");
        assertThat(reqStatus(within)).isEqualTo("APPROVED");
        assertThat(events(within)).containsExactly("APPROVED");
        assertThat(ADMIN.queryForObject("select submitted_at is not null and approved_at is not null "
                + "from rec.requisition where id = ?", Boolean.class, within)).isTrue();

        // P6 / plan vs actual see the open vacancy
        mvc.perform(get(BASE + "/requisitions/open-vacancies").with(as(w.planner())))
                .andExpect(jsonPath("$[0].openVacancies").value(1));
        UUID plan = ADMIN.queryForObject("select id from rec.staffing_plan where tenant_id = ?", UUID.class,
                w.tenant());
        mvc.perform(get(BASE + "/staffing-plans/" + plan + "/actuals").with(as(w.planner())))
                .andExpect(jsonPath("$.total.openVacancies").value(1))
                .andExpect(jsonPath("$.total.actualHc").value(1))
                .andExpect(jsonPath("$.total.pendingApproval").value(0))
                .andExpect(jsonPath("$.total.variance").value(0));
    }

    @Test
    void theRangeMustLieInTheBandUnlessJustifiedAndScopeAndCompensationAreEnforced() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-band");
        UUID position = UUID.randomUUID();
        send(w.planner(), "POST", "/requisitions", requisition(w, position, 1,
                "\"salaryMin\":25000000,\"salaryMax\":35000000"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("out-of-band-justification-required"))
                .andExpect(jsonPath("$.bandMax").value(30000000));
        UUID id = create(w, requisition(w, position, 1, "\"salaryMin\":25000000,\"salaryMax\":35000000,"
                + "\"outOfBandJustification\":\"Thị trường khan hiếm\""), "UNPLANNED");
        mvc.perform(get(BASE + "/requisitions/" + id).with(as(w.planner())))
                .andExpect(jsonPath("$.outOfBand").value(true)).andExpect(jsonPath("$.salaryMax").value(35000000))
                .andExpect(jsonPath("$.bandMin").value(20000000));
        // replacement needs the replaced employee
        send(w.planner(), "POST", "/requisitions", requisition(w, position, 1, "\"reason\":\"REPLACEMENT\"")
                .replace("\"reason\":\"NEW\",", "")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("replaced-employee-required"));

        // a hiring manager scoped to OPS neither raises for SALES nor sees its requisitions; no salary without
        // the compensation permission
        TestUser opsManager = w.userWith(FIX, "ORG_UNIT", List.of(w.unit2().id()),
                RecruitmentPermissions.REQUISITION_VIEW, RecruitmentPermissions.REQUISITION_CREATE);
        send(opsManager, "POST", "/requisitions", requisition(w, position, 1, ""))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("out-of-scope"));
        mvc.perform(get(BASE + "/requisitions/" + id).with(as(opsManager))).andExpect(status().isNotFound());
        UUID ops = UUID.fromString(JsonPath.read(body(send(opsManager, "POST", "/requisitions",
                requisition(w, position, 1, "\"salaryMin\":21000000,\"salaryMax\":22000000")
                        .replace(w.unit().id().toString(), w.unit2().id().toString()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.compensationVisible").value(false))
                .andExpect(jsonPath("$.salaryMin").doesNotExist())), "$.id"));
        mvc.perform(get(BASE + "/requisitions").with(as(opsManager)))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(ops.toString()));
        assertThat(ADMIN.queryForObject("select salary_min_amount from rec.requisition where id = ?",
                java.math.BigDecimal.class, ops)).isEqualByComparingTo("21000000");
    }

    @Test
    void holdCloseAndTheVacancyCountersPublishStatusChanges() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-life");
        UUID id = create(w, requisition(w, UUID.randomUUID(), 2, ""), "UNPLANNED");
        send(w.planner(), "POST", "/requisitions/" + id + "/hold", null).andExpect(status().isConflict());
        send(w.planner(), "POST", "/requisitions/" + id + "/submit", null).andExpect(status().isOk());
        PlanningWorld.decide(mvc, ADMIN, w.manager(), id, "APPROVE");

        send(w.planner(), "POST", "/requisitions/" + id + "/hold", "{\"reason\":\"Tạm dừng ngân sách\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ON_HOLD"));
        send(w.planner(), "POST", "/requisitions/" + id + "/resume", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));

        TenantContext ctx = new TenantContext(w.tenant(), w.planner().userId(), w.planner().identityId().toString(),
                "it", "vi");
        TenantContext.runWith(ctx, () -> {
            vacancies.reserve(id);
            vacancies.reserve(id);
        });
        assertThatThrownBy(() -> TenantContext.runWith(ctx, () -> vacancies.reserve(id)))
                .hasMessageContaining("no free vacancy");
        send(w.planner(), "POST", "/requisitions/" + id + "/close", "{\"reasonCode\":\"NO_LONGER_NEEDED\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("requisition-has-accepted-offers"));
        TenantContext.runWith(ctx, () -> {
            vacancies.fill(id);
            vacancies.fill(id);
        });
        assertThat(reqStatus(id)).isEqualTo("FILLED");
        TenantContext.runWith(ctx, () -> vacancies.reopen(id));
        assertThat(reqStatus(id)).isEqualTo("APPROVED");
        TenantContext.runWith(ctx, () -> vacancies.fill(id));
        assertThat(events(id)).containsExactly("APPROVED", "ON_HOLD", "RESUMED", "FILLED", "REOPENED", "FILLED");

        UUID other = create(w, requisition(w, UUID.randomUUID(), 1, ""), "UNPLANNED");
        send(w.planner(), "POST", "/requisitions/" + other + "/cancel", "{}")
                .andExpect(status().isUnprocessableContent());
        send(w.planner(), "POST", "/requisitions/" + other + "/cancel", "{\"reasonCode\":\"DUPLICATE\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(events(other)).isEmpty();   // never approved: nothing for Core
    }
}
