package vn.yourhrm.payroll;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.yourhrm.attendance.api.AttendancePeriodClosed;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.InsuranceParticipationChanged;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * A pay group with monthly periods of 2027, employees hired a year before, T&amp;A periods closed on demand and the
 * run lifecycle helpers (EP-PAY-08 integration tests: retro, final settlement, suspension / transfer).
 */
abstract class RunWorldSupport extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final String BASE = "/api/v1/payroll/runs";

    @Autowired
    ApplicationEventPublisher events;

    record Emp(UUID person, UUID employment, String no) {
    }

    record World(UUID tenant, UUID le, UUID group, List<Emp> emps, TestUser pay, TestUser hr, TestUser owner,
            TestUser other) {

        Emp emp() {
            return emps.getFirst();
        }
    }

    World world(String slug, String... salaries) throws Exception {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        String[] payPerms = {PayrollPermissions.PAYGROUP_VIEW, PayrollPermissions.PAYGROUP_UPDATE,
                PayrollPermissions.CALENDAR_PUBLISH, PayrollPermissions.RUN_VIEW, PayrollPermissions.RUN_UPDATE,
                PayrollPermissions.RUN_SUBMIT, PayrollPermissions.RUN_UNLOCK, PayrollPermissions.RUN_PAY,
                PayrollPermissions.PIT_VIEW, PayrollPermissions.SI_VIEW, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPONENT_UPDATE, PayrollPermissions.INPUT_VIEW, PayrollPermissions.INPUT_UPDATE,
                PayrollPermissions.SETTLEMENT_VIEW, PayrollPermissions.SETTLEMENT_UPDATE};
        UUID payRole = FIX.role(tenant, "PAY_W", false, payPerms);
        TestUser pay = FIX.user(tenant, "w-pay-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "w-other-" + suffix + "@test.local");
        FIX.assign(pay, payRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, payRole, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);
        List<String> hrCodes = new ArrayList<>(FIX.allCorePermissions());
        hrCodes.add(PayrollPermissions.RUN_VIEW);
        UUID hrRole = FIX.role(tenant, "HR_ADMIN", false, hrCodes.toArray(String[]::new));
        TestUser hr = FIX.user(tenant, "w-hr-" + suffix + "@test.local");
        FIX.assign(hr, hrRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser owner = FIX.owner(tenant);
        PitLedgerIT.pitLaw(tenant);

        String g = send(pay, post("/api/v1/payroll/pay-groups"), """
                {"code":"WRL","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        send(pay, post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate"), "{}")
                .andExpect(status().isOk());
        List<Emp> emps = new ArrayList<>();
        String[] bases = salaries.length == 0 ? new String[] {"20000000"} : salaries;
        for (int i = 0; i < bases.length; i++) {
            Emp e = new Emp(Ids.newId(), Ids.newId(), "W" + i + "-" + suffix);
            hire(tenant, le, group, pay, e, bases[i]);
            emps.add(e);
        }
        return new World(tenant, le, group, emps, pay, hr, owner, other);
    }

    void hire(UUID tenant, UUID le, UUID group, TestUser actor, Emp e, String base) throws Exception {
        in(actor, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, e.person(), e.employment(), JAN1.minusYears(1), false,
                    "NEW", e.no(), "Nguyễn Văn Truy", JAN1.minusYears(1), null, null, "EMPLOYEE", null, null, null,
                    null, null, null, null, null, null, null, List.of()));
            for (String type : List.of("SI", "HI", "UI", "OA_OD")) {
                events.publishEvent(new InsuranceParticipationChanged(tenant, le, e.person(), e.employment(),
                        JAN1.minusYears(1), Ids.newId(), type, true, "FIRST_CONTRACT", null, false, null, null,
                        JAN1.minusYears(1), null, "ACTIVE", "HIRE"));
            }
            events.publishEvent(PayrollRunIT.salary(tenant, le, e.person(), e.employment(), base));
        });
        ADMIN.update("""
                insert into pay.pay_group_assignment (tenant_id, employment_id, pay_group_id, legal_entity_id,
                       valid_from, source)
                values (?, ?, ?, ?, '2026-01-01', 'RULE')""", tenant, e.employment(), group, le);
    }

    /** A salary change from {@code validFrom} recorded now (retro when the month is already paid). */
    void salaryChange(World w, Emp e, LocalDate validFrom, String base) throws Exception {
        in(w.pay(), () -> events.publishEvent(new SalaryChanged(w.tenant(), w.le(), e.person(), e.employment(),
                validFrom, "CHANGE", Ids.newId(), null, "GROSS", "MONTHLY", new BigDecimal(base), null, List.of(),
                null, "VND", null, null, null, List.of(), "ADJUSTMENT", null, validFrom, null, null, null, null, null,
                true, null, false)));
    }

    interface Action {
        void run() throws Exception;
    }

    void in(TestUser u, Action a) throws Exception {
        SimulationIT.in(u, () -> {
            a.run();
            return null;
        });
    }

    UUID period(World w, LocalDate start) {
        return ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                UUID.class, w.tenant(), w.group(), java.sql.Date.valueOf(start));
    }

    record Att(UUID period, UUID result) {
    }

    /**
     * Closes T&amp;A's period of the month (version 1) with the given worked days per employee and publishes it;
     * {@code extraSql} may add lines (e.g. retro deltas) to the result before publishing.
     */
    Att closeAttendance(World w, LocalDate start, int workedDays, java.util.function.BiFunction<UUID, UUID, String>
            extraSql) throws Exception {
        LocalDate end = start.plusMonths(1).minusDays(1);
        UUID payPeriod = period(w, start);
        UUID attPeriod = Ids.newId();
        UUID attResult = Ids.newId();
        String sha = "b".repeat(64);
        StringBuilder sql = new StringBuilder("""
                insert into att.attendance_period (tenant_id, id, legal_entity_id, pay_group_id, pay_period_id,
                       period_start, period_end, status, current_version, closed_at)
                values ('%1$s', '%2$s', '%3$s', '%4$s', '%5$s', '%6$s', '%7$s', 'CLOSED', 1, now());
                insert into att.attendance_result (tenant_id, id, period_id, period_start, result_version,
                       att_date_from, att_date_to, checksum_sha256)
                values ('%1$s', '%8$s', '%2$s', '%6$s', 1, '%6$s', '%7$s', '%9$s');
                """.formatted(w.tenant(), attPeriod, w.le(), w.group(), payPeriod, start, end, attResult, sha));
        for (Emp e : w.emps()) {
            sql.append("""
                    insert into att.attendance_result_line (tenant_id, result_id, period_start, employment_id,
                           segment_from, segment_to, legal_entity_id, category_code, quantity, unit)
                    values ('%s', '%s', '%s', '%s', '%s', '%s', '%s', 'WORKED_DAYS', %d, 'DAY');
                    """.formatted(w.tenant(), attResult, start, e.employment(), start, end, w.le(), workedDays));
        }
        if (extraSql != null) {
            String extra = extraSql.apply(attPeriod, attResult);
            if (extra != null) {
                sql.append(extra);
            }
        }
        ADMIN.execute(sql.toString());
        in(w.pay(), () -> events.publishEvent(new AttendancePeriodClosed(w.tenant(), w.le(), attPeriod, w.group(),
                start, end, attResult, 1, "PERIOD", null, "CLOSE", sha, w.emps().size(), 0)));
        return new Att(attPeriod, attResult);
    }

    ResultActions send(TestUser u, MockHttpServletRequestBuilder b, String json) throws Exception {
        return mvc.perform(b.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions postJson(TestUser u, String path, String json) throws Exception {
        return send(u, post(path), json);
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id"));
    }

    UUID run(World w, LocalDate start, String type) throws Exception {
        return id(postJson(w.pay(), BASE, """
                {"payGroupId":"%s","payPeriodId":"%s","runType":"%s"}""".formatted(w.group(), period(w, start), type))
                .andExpect(status().isCreated()));
    }

    ResultActions calculate(World w, UUID run) throws Exception {
        return postJson(w.pay(), BASE + "/" + run + "/calculate", "");
    }

    void decide(TestUser approver, UUID subjectId) throws Exception {
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subjectId);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
    }

    /** Calculates, submits and approves (two steps) the run. */
    void approve(World w, UUID run) throws Exception {
        calculate(w, run).andExpect(status().isOk());
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isOk());
        decide(w.hr(), run);
        decide(w.owner(), run);
        org.assertj.core.api.Assertions.assertThat(PayrollRunIT.runStatus(run)).isEqualTo("APPROVED");
    }
}
