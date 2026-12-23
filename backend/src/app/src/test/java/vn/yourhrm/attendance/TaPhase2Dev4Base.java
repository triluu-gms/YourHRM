package vn.yourhrm.attendance;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.AttendanceResults;
import vn.yourhrm.attendance.api.PayrollInbound;
import vn.yourhrm.attendance.api.PayrollInbound.PayCalendarPublished;
import vn.yourhrm.attendance.api.PayrollInbound.PayPeriod;
import vn.yourhrm.attendance.api.PayrollInbound.PayrollRunStatusChanged;
import vn.yourhrm.attendance.internal.application.AttendanceLegalParameters;
import vn.yourhrm.attendance.internal.application.schedule.AssignmentProjection;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Shared world of the T&amp;A phase-2 Dev4 integration tests (BR-ATT-064/066/069/070/077/078/081/084): one legal entity,
 * one unit with a line manager, one employee with an ESS user, an HR administrator, an office schedule Mon-Fri, the
 * statutory leave types, and helpers for the period close / lock.
 */
abstract class TaPhase2Dev4Base extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final LocalDate TODAY = LocalDate.now(VN);
    static final LocalDate HIRE = LocalDate.of(2020, 1, 1);
    /** The previous month (its timesheet partition exists): attendance period P1. */
    static final LocalDate P1_START = TODAY.minusMonths(1).withDayOfMonth(1);
    static final LocalDate P1_END = P1_START.with(TemporalAdjusters.lastDayOfMonth());
    static final LocalDate P2_START = P1_END.plusDays(1);
    static final LocalDate P2_END = P2_START.with(TemporalAdjusters.lastDayOfMonth());
    /** The first Monday of the previous month: Monday to Friday lie in P1 and in the past. */
    static final LocalDate MON = P1_START.with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    /** A Monday at least a week ahead. */
    static final LocalDate NEXT_MON = TODAY.plusWeeks(1).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    static final List<String> WAIVE_ALL = List.of("MISSING_PUNCH", "ABSENT_NO_CODE", "PERIOD_NOT_ENDED",
            "NOT_PROCESSED", "QUARANTINED_PUNCH", "PENDING_LEAVE", "PENDING_OVERTIME", "PENDING_CORRECTION",
            "PENDING_TRIP");

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    AssignmentProjection projection;

    @Autowired
    PayrollInbound payroll;

    @Autowired
    AttendanceResults handover;

    record World(UUID tenant, TestUser admin, TestUser ess, TestUser manager, UUID le, TestFixtures.OrgUnit unit,
            Employee emp,
            String employeeNo, UUID pattern) {
        UUID e() {
            return emp.employmentId();
        }
    }

    /** HR permissions of the test administrator (T&amp;A, Core, People). */
    List<String> adminPermissions() {
        List<String> perms = new ArrayList<>(FIX.allCorePermissions());
        perms.addAll(PPL.allHrPermissions());
        perms.addAll(List.of(AttendancePermissions.SCHEDULE_CONFIG_VIEW, AttendancePermissions.SCHEDULE_CONFIG_UPDATE,
                AttendancePermissions.SCHEDULE_ASSIGNMENT_VIEW, AttendancePermissions.SCHEDULE_ASSIGNMENT_UPDATE,
                AttendancePermissions.TIMESHEET_VIEW, AttendancePermissions.TIMESHEET_UPDATE,
                AttendancePermissions.TIMESHEET_CORRECTION_REQUEST,
                AttendancePermissions.LEAVE_TYPE_VIEW, AttendancePermissions.LEAVE_TYPE_UPDATE,
                AttendancePermissions.LEAVE_REQUEST_VIEW, AttendancePermissions.LEAVE_REQUEST_CREATE,
                AttendancePermissions.LEAVE_REQUEST_MANAGE, AttendancePermissions.LEAVE_BALANCE_VIEW,
                AttendancePermissions.LEAVE_BALANCE_ADJUST, AttendancePermissions.PERIOD_VIEW,
                AttendancePermissions.PERIOD_CLOSE, AttendancePermissions.PERIOD_REOPEN,
                AttendancePermissions.PERIOD_HOLD, AttendancePermissions.OVERTIME_VIEW,
                AttendancePermissions.JOB_RUN));
        perms.addAll(extraAdminPermissions());
        return perms;
    }

    /** More permissions a test class gives the administrator. */
    List<String> extraAdminPermissions() {
        return List.of();
    }

    /** More permissions of the ESS user (SELF scope). */
    List<String> extraEssPermissions() {
        return List.of();
    }

    /** More permissions of the line manager (DIRECT_REPORTS scope in addition to the unit). */
    List<String> extraManagerPermissions() {
        return List.of();
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        UUID role = FIX.role(tenant, "TA_ADMIN", false, adminPermissions().toArray(String[]::new));
        TestUser admin = FIX.user(tenant, "ta-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID le = FIX.legalEntity(tenant, "LE1");
        var unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        Employee emp = PPL.employee(tenant, le, unit, "Trần", "Hoa", HIRE);
        String no = ADMIN.queryForObject("select employee_no from hr.employment where id = ?", String.class,
                emp.employmentId());
        List<String> essPerms = new ArrayList<>(List.of(AttendancePermissions.LEAVE_REQUEST_CREATE,
                AttendancePermissions.LEAVE_REQUEST_VIEW, AttendancePermissions.LEAVE_BALANCE_VIEW,
                AttendancePermissions.ESS_VIEW, AttendancePermissions.TIMESHEET_CORRECTION_REQUEST));
        essPerms.addAll(extraEssPermissions());
        TestUser ess = PPL.userWith(tenant, "SELF", List.of(), essPerms.toArray(String[]::new));
        PPL.link(ess, emp);
        List<String> mgrPerms = new ArrayList<>(List.of(AttendancePermissions.LEAVE_REQUEST_VIEW));
        mgrPerms.addAll(extraManagerPermissions());
        TestUser manager = PPL.userWith(tenant, "ORG_UNIT", List.of(unit.id()), mgrPerms.toArray(String[]::new));
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where tenant_id = ? and org_unit_id = ?",
                manager.userId(), tenant, unit.id());
        Map<String, Object> lps = Map.of(AttendanceLegalParameters.BREAK_DUE_AFTER_MIN, 360,
                AttendanceLegalParameters.BREAK_MIN_DAY, 30, AttendanceLegalParameters.BREAK_MIN_NIGHT, 45,
                AttendanceLegalParameters.MAX_NORMAL_HOURS_DAY, 8, AttendanceLegalParameters.MAX_NORMAL_HOURS_WEEK, 48,
                AttendanceLegalParameters.NIGHT_START, "22:00", AttendanceLegalParameters.NIGHT_END, "06:00",
                AttendanceLegalParameters.LEAVE_ANNUAL_BASE_DAYS, 12,
                AttendanceLegalParameters.LEAVE_ANNUAL_PROTECTED_DAYS, 14,
                AttendanceLegalParameters.LEAVE_SENIORITY_STEP_YEARS, 5);
        lps.forEach((k, v) -> TestLegalParameters.define(tenant, k, v));
        TestLegalParameters.define(tenant, AttendanceLegalParameters.LEAVE_SENIORITY_STEP_DAYS, 1);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.LEAVE_PERSONAL_DAYS,
                Map.of("MARRIAGE_SELF", 3, "MARRIAGE_CHILD", 1, "BEREAVEMENT", 3, "UNPAID_FAMILY", 1));
        TestLegalParameters.define(tenant, AttendanceLegalParameters.LEAVE_SERVICE_COUNTED_CAPS,
                Map.of("SICK", 60, "UNPAID_AGREED", 30));
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, ?, 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                tenant, emp.employmentId(), emp.personId(), le, HIRE, Ids.newId());
        TenantContext ctx = new TenantContext(tenant, admin.userId(), admin.identityId().toString(), "it", "vi");
        TenantContext.runWith(ctx, () -> projection.apply(new LineVersion(Ids.newId(), emp.assignmentKey(),
                emp.employmentId(), emp.personId(), "PRIMARY", le, unit.id(), null, null, null, null, null, "STAFF",
                "FULL_TIME", BigDecimal.ONE, HIRE, null), false));
        World w = new World(tenant, admin, ess, manager, le, unit, emp, no, null);
        UUID pattern = schedule(w);
        w = new World(tenant, admin, ess, manager, le, unit, emp, no, pattern);
        postJson(admin, "/leave-types/statutory", "{}").andExpect(status().isOk());
        return w;
    }

    /** A second employee in the same unit (no ESS user), on the same schedule. */
    Employee colleague(World w, String given) throws Exception {
        Employee c = PPL.employee(w.tenant(), w.le(), w.unit(), "Lê", given, HIRE);
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, ?, 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                w.tenant(), c.employmentId(), c.personId(), w.le(), HIRE, Ids.newId());
        call(w, () -> {
            projection.apply(new LineVersion(Ids.newId(), c.assignmentKey(), c.employmentId(), c.personId(),
                    "PRIMARY", w.le(), w.unit().id(), null, null, null, null, null, "STAFF", "FULL_TIME", BigDecimal.ONE,
                    HIRE, null), false);
            return null;
        });
        postJson(w.admin(), "/employments/" + c.employmentId() + "/schedule-assignments", """
                {"assignmentKey":"%s","patternId":"%s","validFrom":"%s"}""".formatted(c.assignmentKey(), w.pattern(),
                P1_START.minusMonths(7))).andExpect(status().isCreated());
        return c;
    }

    static <T> T call(World w, Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(w.tenant(), w.admin().userId(),
                w.admin().identityId().toString(), "it", "vi-VN"), op);
    }

    ResultActions postJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    /** Office shift Mon-Fri 08:00-17:00 (lunch 12-13), weekends REST; returns the pattern id. */
    UUID schedule(World w) throws Exception {
        postJson(w.admin(), "/shifts", """
                {"code":"HC","nameVi":"Hành chính","startTime":"08:00","endTime":"17:00",
                 "breaks":[{"start":"12:00","end":"13:00"}],"graceInMin":5,"graceOutMin":5}""")
                .andExpect(status().isCreated());
        String day = "{\"dayIndex\":%d,\"dayKind\":\"WORK\",\"shiftCode\":\"HC\"}";
        String days = "[" + String.format(day, 0) + "," + String.format(day, 1) + "," + String.format(day, 2) + ","
                + String.format(day, 3) + "," + String.format(day, 4)
                + ",{\"dayIndex\":5,\"dayKind\":\"REST\"},{\"dayIndex\":6,\"dayKind\":\"REST\"}]";
        LocalDate anchor = LocalDate.of(2020, 1, 6);
        UUID pattern = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/schedule-patterns", """
                {"code":"T2T6","nameVi":"Thứ 2 - thứ 6","cycleLengthDays":7,"anchorDate":"%s","days":%s}"""
                .formatted(anchor, days)).andExpect(status().isCreated())), "$.pattern.id"));
        postJson(w.admin(), "/employments/" + w.e() + "/schedule-assignments", """
                {"assignmentKey":"%s","patternId":"%s","validFrom":"%s"}""".formatted(w.emp().assignmentKey(),
                pattern, P1_START.minusMonths(7))).andExpect(status().isCreated());
        return pattern;
    }

    UUID typeId(World w, String code) {
        return ADMIN.queryForObject("select id from att.leave_type where tenant_id = ? and code = ?", UUID.class,
                w.tenant(), code);
    }

    /** An annual policy and {@code days} granted by an HR adjustment in the leave year of {@code date}. */
    void annualBalance(World w, LocalDate date, int days) throws Exception {
        postJson(w.admin(), "/leave-policies", """
                {"leaveTypeId":"%s","code":"AN-ALL","accrualMethod":"NONE","validFrom":"2020-01-01"}"""
                .formatted(typeId(w, "ANNUAL"))).andExpect(status().isCreated());
        postJson(w.admin(), "/employments/" + w.e() + "/leave-adjustments", """
                {"leaveTypeId":"%s","leaveYear":%d,"quantity":%d,"reason":"grant"}"""
                .formatted(typeId(w, "ANNUAL"), date.getYear(), days)).andExpect(status().is2xxSuccessful());
    }

    BigDecimal balance(World w, int year) {
        return ADMIN.queryForObject("""
                select coalesce(sum(quantity), 0) from att.leave_balance_ledger
                 where tenant_id = ? and employment_id = ? and leave_type_id = ? and leave_year = ?""",
                BigDecimal.class, w.tenant(), w.e(), typeId(w, "ANNUAL"), year);
    }

    /** Approves the pending workflow task of a subject as the line manager. */
    void approve(World w, UUID subjectId) throws Exception {
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subjectId);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(w.manager()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
    }

    UUID leave(World w, TestUser who, String json) throws Exception {
        return UUID.fromString(JsonPath.read(body(postJson(who, "/employments/" + w.e() + "/leave-requests", json)
                .andExpect(status().isCreated())), "$.id"));
    }

    void punch(World w, UUID employmentId, LocalDate d, String hhmm, String dir) {
        LocalDateTime local = LocalDateTime.of(d, LocalTime.parse(hhmm));
        ADMIN.update("""
                insert into att.raw_punch (tenant_id, work_date_hint, punch_at, local_ts, tz_name, source,
                       terminal_code, enrol_id, direction, dedup_key, import_job_id, employment_id, legal_entity_id,
                       validation_status)
                values (?, ?, ?, ?, 'Asia/Ho_Chi_Minh', 'IMPORT', 'T01', '101', ?, ?, ?, ?, ?, 'VALID')""",
                w.tenant(), d, java.sql.Timestamp.from(local.atZone(VN).toInstant()), local, dir,
                UUID.randomUUID().toString(), Ids.newId(), employmentId, w.le());
    }

    void recompute(World w, UUID employmentId, LocalDate from, LocalDate to) throws Exception {
        postJson(w.admin(), "/timesheets/recompute", """
                {"employmentIds":["%s"],"from":"%s","to":"%s"}""".formatted(employmentId, from, to))
                .andExpect(status().is2xxSuccessful());
    }

    /** Payroll's calendar with P1 and P2 for the legal entity and a fresh pay group. */
    UUID calendar(World w) throws Exception {
        UUID pg = Ids.newId();
        call(w, () -> payroll.deliver(new PayCalendarPublished(Ids.newId(), w.le(), pg, "FIXED_DAYS",
                new BigDecimal("26"), List.of(new PayPeriod(Ids.newId(), P1_START, P1_END, null, null, null),
                        new PayPeriod(Ids.newId(), P2_START, P2_END, null, null, null)))));
        return pg;
    }

    UUID period(World w, LocalDate start) {
        return ADMIN.queryForObject("select id from att.attendance_period where tenant_id = ? and period_start = ?",
                UUID.class, w.tenant(), start);
    }

    ResultActions close(World w, UUID period, List<String> waive) throws Exception {
        String list = waive.stream().map(s -> "\"" + s + "\"").reduce((a, b) -> a + "," + b).orElse("");
        return postJson(w.admin(), "/attendance-periods/" + period + "/close",
                "{\"waive\":[" + list + "],\"waiveReason\":\"accepted by HR\"}");
    }

    /** Closes P1, has a payroll run hold it and approves the run: P1 is LOCKED. */
    void lock(World w, UUID p1) throws Exception {
        close(w, p1, WAIVE_ALL).andExpect(status().isCreated());
        UUID run = Ids.newId();
        int version = ADMIN.queryForObject("select current_version from att.attendance_period where id = ?",
                Integer.class, p1);
        call(w, () -> handover.acquireHold(p1, version, run, null));
        call(w, () -> payroll.deliver(new PayrollRunStatusChanged(Ids.newId(), run, "APPROVED", List.of())));
    }

    String periodStatus(UUID id) {
        return ADMIN.queryForObject("select status from att.attendance_period where id = ?", String.class, id);
    }
}
