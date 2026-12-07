package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.AssignmentEvents.AssignmentChanged;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-PAY-021 (BR-PAY-085, IF-PAY-P-19) through the REST API and People's events as {@code yhrm_app_pay}: rules by
 * employee category, ambiguity rejected, assignment on hire, re-assignment on a primary-assignment change, manual
 * override with a reason, frozen runs, cancel of an override, termination, the exception list and the batch
 * assignment; {@code pay.PayGroupAssigned} in the outbox and handed to T&amp;A.
 */
class PayGroupAssignmentIT extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);

    @Autowired
    ApplicationEventPublisher events;

    record World(UUID tenant, UUID le, UUID office, UUID factory, TestUser admin, TestUser otherLeAdmin) {
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID otherLe = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "PAY_ASSIGN", false, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.PAYGROUP_ASSIGN);
        TestUser admin = FIX.user(tenant, "pga-admin-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "pga-other-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, role, "LEGAL_ENTITY", List.of(otherLe), true, TestFixtures.EPOCH, null);
        UUID office = group(admin, le, "VP");
        UUID factory = group(admin, le, "NM");
        return new World(tenant, le, office, factory, admin, other);
    }

    UUID group(TestUser admin, UUID le, String code) throws Exception {
        return UUID.fromString(JsonPath.read(body(send(admin, "/api/v1/payroll/pay-groups", """
                {"code":"%s","nameVi":"Nhóm %s","legalEntityId":"%s","payDay":5,"payDayMonthOffset":1,
                 "stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(code, code, le))
                .andExpect(status().isCreated())), "$.id"));
    }

    ResultActions send(TestUser user, String path, String json) throws Exception {
        return mvc.perform(post(path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    UUID rule(World w, UUID group, String category, int priority) throws Exception {
        return UUID.fromString(JsonPath.read(body(send(w.admin(), "/api/v1/payroll/pay-group-rules", """
                {"payGroupId":"%s","employeeCategoryCode":"%s","priority":%d,"validFrom":"2026-01-01"}"""
                .formatted(group, category, priority)).andExpect(status().isCreated())), "$.id"));
    }

    UUID hire(World w, String category) throws Exception {
        UUID employment = Ids.newId();
        SimulationIT.in(w.admin(), () -> {
            events.publishEvent(new EmployeeHired(w.tenant(), w.le(), Ids.newId(), employment, JAN1, false, "NEW",
                    "E-" + employment.toString().substring(28), "Nguyễn Văn Gán", JAN1, null, null, "EMPLOYEE",
                    category, null, null, null, null, null, null, null, null, null, List.of()));
            return null;
        });
        return employment;
    }

    List<Map<String, Object>> rows(World w, UUID employment) {
        return ADMIN.queryForList("""
                select g.code, a.valid_from::text as f, a.valid_to::text as t, a.source, a.status
                  from pay.pay_group_assignment a join pay.pay_group g on g.tenant_id = a.tenant_id
                   and g.id = a.pay_group_id
                 where a.tenant_id = ? and a.employment_id = ? order by a.status, a.valid_from""", w.tenant(),
                employment);
    }

    static Map<String, Object> row(String code, String from, String to, String source) {
        java.util.LinkedHashMap<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("code", code);
        m.put("f", from);
        m.put("t", to);
        m.put("source", source);
        m.put("status", "ACTIVE");
        return m;
    }

    @Test
    void rulesAssignOnHireAndOnAPrimaryAssignmentChange() throws Exception {
        World w = world("pay-group-assign");
        rule(w, w.office(), "OFFICE", 100);
        rule(w, w.factory(), "FACTORY", 100);
        // NULL category = any: could match the same employment with the same priority
        send(w.admin(), "/api/v1/payroll/pay-group-rules", """
                {"payGroupId":"%s","priority":100,"validFrom":"2027-06-01"}""".formatted(w.factory()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("pay-group-rule-ambiguous"));

        UUID e = hire(w, "OFFICE");
        assertThat(rows(w, e)).containsExactly(row("VP", "2027-01-01", null, "RULE"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.outbox_event where tenant_id = ? and aggregate_id = ?
                   and event_type = 'pay.PayGroupAssigned'""", Integer.class, w.tenant(), e)).isEqualTo(1);
        // handed to T&A (ATT-C-24)
        assertThat(ADMIN.queryForObject("""
                select pay_group_id from att.ext_pay_pay_group_assignment where tenant_id = ? and employment_id = ?""",
                UUID.class, w.tenant(), e)).isEqualTo(w.office());

        SimulationIT.in(w.admin(), () -> {
            events.publishEvent(new AssignmentChanged(w.tenant(), w.le(), Ids.newId(), e, LocalDate.of(2027, 4, 1),
                    "CHANGE", Ids.newId(), Ids.newId(), "PRIMARY", "TRANSFER", null, null, null, null, null, null,
                    null, null, null, List.of(), null, LocalDate.of(2027, 4, 1), null, null, null, null, false, null,
                    false, "FACTORY", null));
            return null;
        });
        assertThat(rows(w, e)).containsExactly(row("VP", "2027-01-01", "2027-04-01", "RULE"),
                row("NM", "2027-04-01", null, "RULE"));
        assertThat(ADMIN.queryForList("""
                select valid_from::text || '|' || coalesce(valid_to::text, '') from att.ext_pay_pay_group_assignment
                 where tenant_id = ? and employment_id = ? order by valid_from""", String.class, w.tenant(), e))
                .containsExactly("2027-01-01|2027-04-01", "2027-04-01|");

        // terminated on 15/08: the rows end on 16/08 (P8-03)
        SimulationIT.in(w.admin(), () -> {
            events.publishEvent(new EmployeeTerminated(w.tenant(), w.le(), Ids.newId(), e,
                    LocalDate.of(2027, 8, 15), Ids.newId(), null, "RESIGNATION", null, null,
                    LocalDate.of(2027, 8, 15), LocalDate.of(2027, 8, 15), null, null, null, List.of(), null, null,
                    false));
            return null;
        });
        assertThat(rows(w, e)).containsExactly(row("VP", "2027-01-01", "2027-04-01", "RULE"),
                row("NM", "2027-04-01", "2027-08-16", "RULE"));
    }

    @Test
    void aManualOverrideNeedsAReasonAndStaysClearOfFrozenRuns() throws Exception {
        World w = world("pay-group-override");
        rule(w, w.office(), "OFFICE", 100);
        UUID e = hire(w, "OFFICE");

        send(w.admin(), "/api/v1/payroll/pay-group-assignments", """
                {"employmentId":"%s","payGroupId":"%s","validFrom":"2027-03-01","validTo":"2027-05-01"}"""
                .formatted(e, w.factory())).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("reason-required"));
        // another legal entity's administrator does not see the employment
        send(w.otherLeAdmin(), "/api/v1/payroll/pay-group-assignments", """
                {"employmentId":"%s","payGroupId":"%s","validFrom":"2027-03-01","reasonCode":"PROJECT"}"""
                .formatted(e, w.factory())).andExpect(status().isNotFound());

        String touched = body(send(w.admin(), "/api/v1/payroll/pay-group-assignments", """
                {"employmentId":"%s","payGroupId":"%s","validFrom":"2027-03-01","validTo":"2027-05-01",
                 "reasonCode":"project"}""".formatted(e, w.factory())).andExpect(status().isOk()));
        assertThat((List<?>) JsonPath.read(touched, "$")).hasSize(3);
        assertThat(rows(w, e)).containsExactly(row("VP", "2027-01-01", "2027-03-01", "RULE"),
                row("NM", "2027-03-01", "2027-05-01", "MANUAL"), row("VP", "2027-05-01", null, "RULE"));

        UUID manualId = ADMIN.queryForObject("""
                select id from pay.pay_group_assignment where tenant_id = ? and employment_id = ? and source = 'MANUAL'""",
                UUID.class, w.tenant(), e);

        // a frozen run of January blocks an override reaching into it
        UUID jan = RunFixtures.period(ADMIN, w.tenant(), w.office(), JAN1, LocalDate.of(2027, 1, 31));
        RunFixtures.run(ADMIN, w.tenant(), w.office(), jan, w.le(), "APPROVED");
        send(w.admin(), "/api/v1/payroll/pay-group-assignments", """
                {"employmentId":"%s","payGroupId":"%s","validFrom":"2027-01-15","reasonCode":"PROJECT"}"""
                .formatted(e, w.factory())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("assignment-period-frozen"));

        // cancelling the override hands the range back to the rules
        mvc.perform(post("/api/v1/payroll/pay-group-assignments/" + manualId + "/cancel").with(as(w.admin())))
                .andExpect(status().isOk());
        assertThat(rows(w, e)).containsExactly(row("VP", "2027-01-01", "2027-03-01", "RULE"),
                row("VP", "2027-03-01", "2027-05-01", "RULE"), row("VP", "2027-05-01", null, "RULE"));
        mvc.perform(post("/api/v1/payroll/pay-group-assignments/" + manualId + "/cancel").with(as(w.admin())))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/v1/payroll/pay-group-assignments").param("employmentId", e.toString())
                .with(as(w.admin()))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void employmentsWithoutAPayGroupAreListedAndAssignedInABatch() throws Exception {
        World w = world("pay-group-unassigned");
        UUID e = hire(w, "SALES");
        assertThat(rows(w, e)).isEmpty();
        mvc.perform(get("/api/v1/payroll/pay-group-assignments/unassigned").param("legalEntityId", w.le().toString())
                .param("asOf", "2027-02-01").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].employmentId").value(e.toString()));
        mvc.perform(get("/api/v1/payroll/pay-group-assignments/unassigned").param("asOf", "2027-02-01")
                .with(as(w.otherLeAdmin()))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));

        rule(w, w.office(), "SALES", 100);
        send(w.admin(), "/api/v1/payroll/pay-group-assignments/apply-rules", """
                {"legalEntityId":"%s","asOf":"2027-02-01"}""".formatted(w.le()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.assigned.length()").value(1))
                .andExpect(jsonPath("$.unmatched.length()").value(0));
        assertThat(rows(w, e)).containsExactly(row("VP", "2027-01-01", null, "RULE"));
        mvc.perform(get("/api/v1/payroll/pay-group-assignments/unassigned").param("legalEntityId", w.le().toString())
                .param("asOf", "2027-02-01").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }
}
