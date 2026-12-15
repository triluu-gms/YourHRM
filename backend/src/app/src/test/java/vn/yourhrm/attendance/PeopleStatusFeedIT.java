package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.WorkSchedules;
import vn.yourhrm.attendance.api.WorkSchedules.PlannedDay;
import vn.yourhrm.attendance.internal.application.AttendanceLegalParameters;
import vn.yourhrm.attendance.internal.application.leave.LeaveBalanceService;
import vn.yourhrm.attendance.internal.application.schedule.AssignmentProjection;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.people.api.ContractEvents;
import vn.yourhrm.people.api.ContractEvents.ContractChanged;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.PersonEvents.PersonalDataChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Q12 (decision-log §16, BRD review 2026-12-07 §3.3): the People facts T&amp;A projects itself.
 * <ul>
 *   <li>ATT-005 (Labour Code Art. 112(2)): the nationality from {@code people.EmployeeHired} v2 /
 *       {@code people.PersonalDataChanged} / People's directory makes the FOREIGNERS holidays of the calendar apply to
 *       the employee's planned days (daily processing, leave-day count, OT day type);</li>
 *   <li>ATT-039: {@code people.ContractChanged} v2 SUSPENDED / RESUMED marks the suspended days SUSPENDED (code TH)
 *       instead of absent, re-processes them (CLOSED periods stay frozen, LOCKED ones get a retro request) and keeps
 *       them out of the leave accrual, recomputing the accrual already booked for past months (an ADJUST correction;
 *       dated today when the month is in a CLOSED / LOCKED period); days before the hire are NOT_EMPLOYED.</li>
 * </ul>
 * Events are published in-process outside a transaction, as People's after-commit delivery does.
 */
class PeopleStatusFeedIT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final LocalDate TODAY = LocalDate.now(VN);
    /** A Monday of the previous month (its timesheet partition exists, and the whole week is in the past). */
    static final LocalDate MON = TODAY.minusMonths(1).withDayOfMonth(1)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    static final LocalDate HIRE = LocalDate.of(2020, 1, 1);
    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    BusinessClock clock;

    @Autowired
    AssignmentProjection projection;

    @Autowired
    WorkSchedules schedules;

    @Autowired
    LeaveBalanceService balances;

    record World(UUID tenant, TestUser admin, UUID le, Employee emp) {
        UUID e() {
            return emp.employmentId();
        }

        UUID person() {
            return emp.personId();
        }
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        List<String> perms = new ArrayList<>(FIX.allCorePermissions());
        perms.addAll(PPL.allHrPermissions());
        perms.addAll(List.of(AttendancePermissions.SCHEDULE_CONFIG_VIEW, AttendancePermissions.SCHEDULE_CONFIG_UPDATE,
                AttendancePermissions.SCHEDULE_ASSIGNMENT_VIEW, AttendancePermissions.SCHEDULE_ASSIGNMENT_UPDATE,
                AttendancePermissions.TIMESHEET_VIEW, AttendancePermissions.TIMESHEET_UPDATE,
                AttendancePermissions.INTEGRATION_VIEW, AttendancePermissions.INTEGRATION_RESYNC,
                AttendancePermissions.LEAVE_TYPE_VIEW, AttendancePermissions.LEAVE_TYPE_UPDATE,
                AttendancePermissions.LEAVE_BALANCE_VIEW, AttendancePermissions.LEAVE_BALANCE_ADJUST));
        UUID role = FIX.role(tenant, "TA_ADMIN", false, perms.toArray(String[]::new));
        TestUser admin = FIX.user(tenant, "ta-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        Map<String, Object> lps = Map.of(AttendanceLegalParameters.BREAK_DUE_AFTER_MIN, 360,
                AttendanceLegalParameters.BREAK_MIN_DAY, 30, AttendanceLegalParameters.BREAK_MIN_NIGHT, 45,
                AttendanceLegalParameters.MAX_NORMAL_HOURS_DAY, 8, AttendanceLegalParameters.MAX_NORMAL_HOURS_WEEK, 48,
                AttendanceLegalParameters.NIGHT_START, "22:00", AttendanceLegalParameters.NIGHT_END, "06:00",
                AttendanceLegalParameters.LEAVE_ANNUAL_BASE_DAYS, 12,
                AttendanceLegalParameters.LEAVE_ANNUAL_PROTECTED_DAYS, 14,
                AttendanceLegalParameters.LEAVE_SENIORITY_STEP_YEARS, 5);
        lps.forEach((k, v) -> TestLegalParameters.define(tenant, k, v));
        TestLegalParameters.define(tenant, AttendanceLegalParameters.LEAVE_SENIORITY_STEP_DAYS, 1);
        UUID le = FIX.legalEntity(tenant, "LE1");
        var unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        Employee emp = PPL.employee(tenant, le, unit, "Kim", "Min", HIRE);
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, ?, 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                tenant, emp.employmentId(), emp.personId(), le, HIRE, Ids.newId());
        TenantContext.runWith(ctx(tenant, admin), () -> projection.apply(new LineVersion(Ids.newId(),
                emp.assignmentKey(), emp.employmentId(), emp.personId(), "PRIMARY", le, unit.id(), null, null, null,
                null, null, "STAFF", "FULL_TIME", BigDecimal.ONE, HIRE, null), false));
        return new World(tenant, admin, le, emp);
    }

    static TenantContext ctx(UUID tenant, TestUser admin) {
        return new TenantContext(tenant, admin.userId(), admin.identityId().toString(), "it", "vi");
    }

    void publish(World w, Object event) {
        TenantContext.runWith(ctx(w.tenant(), w.admin()), () -> events.publishEvent(event));
    }

    <T> T call(World w, Supplier<T> s) throws Exception {
        return TenantContext.callWith(ctx(w.tenant(), w.admin()), s::get);
    }

    ResultActions postJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    /** Office shift Mon-Fri, weekends REST, assigned from {@code from} (processes the days since then). */
    void schedule(World w, LocalDate from) throws Exception {
        postJson(w.admin(), "/shifts", """
                {"code":"HC","nameVi":"Hành chính","startTime":"08:00","endTime":"17:00",
                 "breaks":[{"start":"12:00","end":"13:00"}],"graceInMin":5,"graceOutMin":5}""")
                .andExpect(status().isCreated());
        String day = "{\"dayIndex\":%d,\"dayKind\":\"WORK\",\"shiftCode\":\"HC\"}";
        String days = "[" + String.format(day, 0) + "," + String.format(day, 1) + "," + String.format(day, 2) + ","
                + String.format(day, 3) + "," + String.format(day, 4)
                + ",{\"dayIndex\":5,\"dayKind\":\"REST\"},{\"dayIndex\":6,\"dayKind\":\"REST\"}]";
        UUID pattern = UUID.fromString(JsonPath.read(postJson(w.admin(), "/schedule-patterns", """
                {"code":"T2T6","nameVi":"Thứ 2 - thứ 6","cycleLengthDays":7,"anchorDate":"%s","days":%s}"""
                .formatted(LocalDate.of(2020, 1, 6), days)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.pattern.id"));
        postJson(w.admin(), "/employments/" + w.e() + "/schedule-assignments", """
                {"assignmentKey":"%s","patternId":"%s","validFrom":"%s"}""".formatted(w.emp().assignmentKey(),
                pattern, from)).andExpect(status().isCreated());
    }

    /** A calendar for the whole legal entity with one national day for foreigners of {@code nationality}. */
    void foreignHoliday(World w, LocalDate date, String nationality) {
        UUID cal = Ids.newId();
        ADMIN.update("""
                insert into att.holiday_calendar (tenant_id, id, code, name_vi, name_en, source)
                values (?, ?, ?, 'Lịch lễ', 'Holidays', 'CUSTOM')""", w.tenant(), cal, "HC-" + cal.toString()
                .substring(24));
        ADMIN.update("""
                insert into att.holiday_date (tenant_id, calendar_id, holiday_date, day_type, holiday_code, name_vi,
                       eligibility, nationality_code)
                values (?, ?, ?, 'PUBLIC', 'FOREIGN_NATIONAL_DAY', 'Quốc khánh', 'FOREIGNERS', ?)""",
                w.tenant(), cal, date, nationality);
        ADMIN.update("""
                insert into att.holiday_calendar_assignment (tenant_id, calendar_id, legal_entity_id, valid_from)
                values (?, ?, ?, date '2020-01-01')""", w.tenant(), cal, w.le());
    }

    Map<String, Object> day(World w, LocalDate d) {
        return ADMIN.queryForMap("""
                select day_type, day_status, primary_code, codes::text as codes, calc_version
                  from att.daily_timesheet where tenant_id = ? and employment_id = ? and work_date = ?""",
                w.tenant(), w.e(), d);
    }

    String nationality(World w, UUID person) {
        List<String> r = ADMIN.queryForList("select nationality_code || '/' || source from att.ext_hr_person"
                + " where tenant_id = ? and person_id = ?", String.class, w.tenant(), person);
        return r.isEmpty() ? "none" : r.getFirst();
    }

    static PersonalDataChanged personal(World w, List<String> fields, String nationality) {
        return new PersonalDataChanged(w.tenant(), w.person(), TODAY, fields, nationality, null, null,
                "PERSON_UPDATED");
    }

    static ContractChanged suspension(World w, String subtype, UUID suspensionId, LocalDate effective,
            LocalDate from, LocalDate until) {
        return new ContractChanged(w.tenant(), w.le(), w.person(), w.e(), effective, subtype, Ids.newId(), "HD-1",
                "INDEFINITE", HIRE, null, null, null, null, null, null, List.of(), suspensionId, "AGREEMENT", until,
                false, false, null, from);
    }

    // ============================================================================================ ATT-005

    @Test
    void theNationalityMakesTheForeignersHolidaysApply() throws Exception {
        World w = world("att-q12-nat");
        LocalDate national = MON.plusDays(2);
        foreignHoliday(w, national, "KR");
        schedule(w, MON);
        // nationality unknown: the foreigners' day is an ordinary working day (absent without punches)
        assertThat(day(w, national)).containsEntry("day_type", "WORKDAY").containsEntry("day_status", "ABSENT");

        // a change of another field never touches the nationality
        publish(w, personal(w, List.of("family_name"), null));
        assertThat(nationality(w, w.person())).isEqualTo("none");

        // the nationality changes to KR: the day is re-processed as a public holiday
        publish(w, personal(w, List.of("nationality_code", "family_name"), "KR"));
        assertThat(nationality(w, w.person())).isEqualTo("KR/PERSONAL_DATA");
        assertThat(day(w, national)).containsEntry("day_type", "PUBLIC_HOLIDAY")
                .containsEntry("day_status", "HOLIDAY");
        // the planned days (leave-day count, OT day type) see it, too: not a working day any more
        PlannedDay planned = call(w, () -> schedules.plan(w.e(), national, national)).getFirst();
        assertThat(planned.holiday()).isNotNull();
        assertThat(planned.holiday().foreignersOnly()).isTrue();
        assertThat(planned.isWorkingDay()).isFalse();
        assertThat(day(w, MON.plusDays(1))).containsEntry("day_type", "WORKDAY");

        // a national day of another nationality does not apply
        publish(w, personal(w, List.of("nationality_code"), "JP"));
        assertThat(day(w, national)).containsEntry("day_type", "WORKDAY").containsEntry("day_status", "ABSENT");

        // VN (or cleared) never gets the foreigners' days
        publish(w, personal(w, List.of("nationality_code"), "KR"));
        assertThat(day(w, national)).containsEntry("day_type", "PUBLIC_HOLIDAY");
        publish(w, personal(w, List.of("nationality_code"), null));
        assertThat(ADMIN.queryForObject("select nationality_code from att.ext_hr_person where tenant_id = ?"
                + " and person_id = ?", String.class, w.tenant(), w.person())).isNull();
        assertThat(day(w, national)).containsEntry("day_type", "WORKDAY");
    }

    @Test
    void aHireCarriesTheNationalityAndTheDirectoryBackfillsIt() throws Exception {
        World w = world("att-q12-hire");
        // EmployeeHired v2 with a nationality: projected as is
        UUID person = Ids.newId();
        UUID employment = Ids.newId();
        publish(w, hired(w, person, employment, "jp"));
        assertThat(nationality(w, person)).isEqualTo("JP/HIRED");
        // a later hire without one (pre-v2 publisher, or not recorded) never clears it
        publish(w, hired(w, person, Ids.newId(), null));
        assertThat(nationality(w, person)).isEqualTo("JP/HIRED");

        // backfill from People's directory (PersonSummary.nationalityCode) for the persons without a row
        ADMIN.update("update hr.person set nationality_code = 'KR' where tenant_id = ? and id = ?", w.tenant(),
                w.person());
        mvc.perform(post(BASE + "/integration/people/nationality/resync").param("onlyMissing", "true")
                        .with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.persons").value(1))
                .andExpect(jsonPath("$.updated").value(1));
        assertThat(nationality(w, w.person())).isEqualTo("KR/DIRECTORY");
        // the hire events' employment is not in People: not visible, left as it is
        mvc.perform(post(BASE + "/integration/people/nationality/resync").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.updated").value(0))
                .andExpect(jsonPath("$.notVisible").value(1));
        assertThat(nationality(w, person)).isEqualTo("JP/HIRED");
    }

    static EmployeeHired hired(World w, UUID person, UUID employment, String nationality) {
        LocalDate hd = LocalDate.of(2021, 1, 1);
        return new EmployeeHired(w.tenant(), w.le(), person, employment, hd, false, "NEW", "NV-" + employment
                .toString().substring(30), "Tanaka", hd, hd, hd, "EMPLOYEE", "STAFF", "FULL_TIME", null, null, null,
                null, null, null, null, null, List.of(), nationality);
    }

    // ============================================================================================ ATT-039

    @Test
    void suspendedDaysAreSuspendedNotAbsentUntilTheReturn() throws Exception {
        World w = world("att-q12-susp");
        schedule(w, MON);
        assertThat(day(w, MON.plusDays(1))).containsEntry("day_status", "ABSENT").containsEntry("primary_code", "V");

        // suspended from Tuesday, open-ended: every day from then is SUSPENDED (TH), weekly rest days count 0
        UUID suspension = Ids.newId();
        publish(w, suspension(w, ContractEvents.SUSPENDED, suspension, MON.plusDays(1), MON.plusDays(1), null));
        assertThat(day(w, MON)).containsEntry("day_status", "ABSENT");
        for (int i = 1; i <= 6; i++) {
            assertThat(day(w, MON.plusDays(i))).containsEntry("day_status", "SUSPENDED")
                    .containsEntry("primary_code", "TH");
        }
        assertThat(String.valueOf(day(w, MON.plusDays(1)).get("codes"))).contains("TH").contains("1");
        assertThat(String.valueOf(day(w, MON.plusDays(5)).get("codes"))).contains("\"qty\": 0");

        // the return is recorded: back at work on Thursday (effectiveDate), last suspended day Wednesday
        publish(w, suspension(w, ContractEvents.RESUMED, suspension, MON.plusDays(3), MON.plusDays(1),
                MON.plusDays(2)));
        assertThat(ADMIN.queryForMap("""
                select status, suspended_from::text as f, suspended_until::text as u, return_date::text as r
                  from att.ext_hr_contract_suspension where tenant_id = ? and suspension_id = ?""",
                w.tenant(), suspension)).containsEntry("status", "ENDED")
                .containsEntry("f", MON.plusDays(1).toString()).containsEntry("u", MON.plusDays(2).toString())
                .containsEntry("r", MON.plusDays(3).toString());
        assertThat(day(w, MON.plusDays(2))).containsEntry("day_status", "SUSPENDED");
        assertThat(day(w, MON.plusDays(3))).containsEntry("day_status", "ABSENT").containsEntry("primary_code", "V");
        assertThat(day(w, MON.plusDays(5))).containsEntry("day_status", "REST");

        // a late SUSPENDED copy (bus redelivery with other content) never reopens the ended suspension
        publish(w, suspension(w, ContractEvents.SUSPENDED, suspension, MON.plusDays(1), MON.plusDays(1),
                MON.plusDays(6)));
        assertThat(day(w, MON.plusDays(3))).containsEntry("day_status", "ABSENT");

        // other contract subtypes do not enter the inbox
        publish(w, new ContractChanged(w.tenant(), w.le(), w.person(), w.e(), MON, ContractEvents.APPENDIX,
                Ids.newId(), "HD-1", "INDEFINITE", HIRE, null, null, null, null, Ids.newId(), "PL-1",
                List.of("WORK_PLACE"), null, null, null, false));
        assertThat(ADMIN.queryForList("""
                select status from att.inbox_message where tenant_id = ? and event_type = 'people.ContractChanged'
                 order by received_at""", String.class, w.tenant())).containsExactly("PROCESSED", "PROCESSED",
                "SKIPPED");
    }

    @Test
    void closedPeriodsStayFrozenAndLockedOnesGetARetroRequest() throws Exception {
        World w = world("att-q12-frozen");
        schedule(w, MON);
        UUID closed = Ids.newId();
        ADMIN.update("""
                insert into att.attendance_period (tenant_id, id, legal_entity_id, pay_group_id, period_start,
                       period_end, status, current_version)
                values (?, ?, ?, ?, ?, ?, 'CLOSED', 1)""", w.tenant(), closed, w.le(), Ids.newId(), MON,
                MON.plusDays(2));
        UUID locked = Ids.newId();
        ADMIN.update("""
                insert into att.attendance_period (tenant_id, id, legal_entity_id, pay_group_id, period_start,
                       period_end, status, current_version, locked_version)
                values (?, ?, ?, ?, ?, ?, 'LOCKED', 1, 1)""", w.tenant(), locked, w.le(), Ids.newId(),
                MON.plusDays(3), MON.plusDays(4));

        publish(w, suspension(w, ContractEvents.SUSPENDED, Ids.newId(), MON, MON, MON.plusDays(6)));
        // CLOSED: frozen (reopen and re-close to take it in); LOCKED: untouched, recorded for the retro delta
        assertThat(day(w, MON.plusDays(1))).containsEntry("day_status", "ABSENT");
        assertThat(day(w, MON.plusDays(3))).containsEntry("day_status", "ABSENT");
        assertThat(ADMIN.queryForMap("""
                select status, first_date::text as f, last_date::text as l from att.retro_request
                 where tenant_id = ? and period_id = ?""", w.tenant(), locked)).containsEntry("status", "PENDING")
                .containsEntry("f", MON.plusDays(3).toString()).containsEntry("l", MON.plusDays(4).toString());
        // days of no period are processed
        assertThat(day(w, MON.plusDays(5))).containsEntry("day_status", "SUSPENDED");
    }

    @Test
    void daysBeforeTheHireAreNotEmployedNotAbsent() throws Exception {
        World w = world("att-q12-ne");
        schedule(w, MON);
        // the week was processed while employed; the hire is then corrected to Wednesday
        ADMIN.update("update att.ext_hr_employment set hire_date = ? where tenant_id = ? and employment_id = ?",
                MON.plusDays(2), w.tenant(), w.e());
        postJson(w.admin(), "/timesheets/recompute", """
                {"employmentIds":["%s"],"from":"%s","to":"%s"}""".formatted(w.e(), MON, MON.plusDays(6)))
                .andExpect(status().isOk());
        assertThat(day(w, MON)).containsEntry("day_status", "NOT_EMPLOYED").containsEntry("primary_code", "NE");
        assertThat(day(w, MON.plusDays(2))).containsEntry("day_status", "ABSENT");
    }

    @Test
    void aFullySuspendedMonthEarnsNoAnnualLeave() throws Exception {
        World w = world("att-q12-accrual");
        YearMonth suspendedMonth = YearMonth.from(TODAY).minusMonths(2);
        YearMonth workedMonth = suspendedMonth.minusMonths(1);
        schedule(w, workedMonth.atDay(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
        postJson(w.admin(), "/leave-types/statutory", "{}").andExpect(status().isOk());
        UUID annual = ADMIN.queryForObject("select id from att.leave_type where tenant_id = ? and code = 'ANNUAL'",
                UUID.class, w.tenant());
        postJson(w.admin(), "/leave-policies", """
                {"leaveTypeId":"%s","code":"AN-ALL","accrualMethod":"MONTHLY","carryOverMaxDays":5,
                 "carryOverExpiryMonths":3,"expiryAction":"FORFEIT","validFrom":"2020-01-01"}"""
                .formatted(annual)).andExpect(status().isCreated());

        publish(w, suspension(w, ContractEvents.SUSPENDED, Ids.newId(), suspendedMonth.atDay(1),
                suspendedMonth.atDay(1), suspendedMonth.atEndOfMonth()));

        String acc = "{\"legalEntityId\":\"%s\",\"month\":\"%s\"}";
        postJson(w.admin(), "/leave-balances/accrual", acc.formatted(w.le(), suspendedMonth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.written").value(0));
        postJson(w.admin(), "/leave-balances/accrual", acc.formatted(w.le(), workedMonth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.written").value(1));
    }

    /** What is booked for the month: its ACCRUE row plus the corrections of a later recompute. */
    static BigDecimal booked(World w, YearMonth m) {
        return ADMIN.queryForObject("""
                select coalesce(sum(quantity), 0) from att.leave_balance_ledger
                 where tenant_id = ? and employment_id = ? and accrual_month = ?
                   and (txn_type = 'ACCRUE' or ref_type = 'ACCRUAL_RECALC')""", BigDecimal.class, w.tenant(), w.e(),
                m.atDay(1));
    }

    @Test
    void accrualAlreadyBookedIsRecomputedWhenASuspensionArrivesLate() throws Exception {
        World w = world("att-q12-recalc");
        YearMonth m3 = YearMonth.from(TODAY).minusMonths(1);
        YearMonth m2 = m3.minusMonths(1);
        YearMonth m1 = m2.minusMonths(1);
        schedule(w, m1.atDay(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
        postJson(w.admin(), "/leave-types/statutory", "{}").andExpect(status().isOk());
        UUID annual = ADMIN.queryForObject("select id from att.leave_type where tenant_id = ? and code = 'ANNUAL'",
                UUID.class, w.tenant());
        postJson(w.admin(), "/leave-policies", """
                {"leaveTypeId":"%s","code":"AN-ALL","accrualMethod":"MONTHLY","carryOverMaxDays":5,
                 "carryOverExpiryMonths":3,"expiryAction":"FORFEIT","validFrom":"2020-01-01"}"""
                .formatted(annual)).andExpect(status().isCreated());
        String acc = "{\"legalEntityId\":\"%s\",\"month\":\"%s\"}";
        for (YearMonth m : List.of(m1, m2, m3)) {
            postJson(w.admin(), "/leave-balances/accrual", acc.formatted(w.le(), m))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.written").value(1));
        }
        BigDecimal a1 = booked(w, m1);
        BigDecimal a2 = booked(w, m2);
        BigDecimal a3 = booked(w, m3);
        assertThat(a2).isPositive();
        // the payroll of m2 is already locked: its days belong to a LOCKED period. The test database only has
        // daily_timesheet partitions from last month on (the nightly job's window), so m2's partition is added here
        // and its days are computed explicitly. m2 may end on a rest day, which the lock check must not depend on.
        // as the schema owner, like the migrations: a partition owned by the test user breaks SchemaMigrationIT
        ADMIN.execute("SET ROLE yhrm_owner; call sys.create_range_partitions('att.daily_timesheet', 'month', date '"
                + m2.atDay(1) + "', 1); RESET ROLE");
        postJson(w.admin(), "/timesheets/recompute", """
                {"employmentIds":["%s"],"from":"%s","to":"%s"}""".formatted(w.e(), m2.atDay(1), m2.atEndOfMonth()))
                .andExpect(status().isOk());
        UUID locked = Ids.newId();
        ADMIN.update("""
                insert into att.attendance_period (tenant_id, id, legal_entity_id, pay_group_id, period_start,
                       period_end, status, current_version, locked_version)
                values (?, ?, ?, ?, ?, ?, 'LOCKED', 1, 1)""", w.tenant(), locked, w.le(), Ids.newId(), m2.atDay(1),
                m2.atEndOfMonth());
        assertThat(ADMIN.update("update att.daily_timesheet set period_id = ? where tenant_id = ? and employment_id = ?"
                + " and work_date between ? and ?", locked, w.tenant(), w.e(), m2.atDay(1), m2.atEndOfMonth()))
                .isPositive();

        // People reports late that the whole of m2 was a suspension [verify-legal: earns no annual leave]
        UUID suspension = Ids.newId();
        publish(w, suspension(w, ContractEvents.SUSPENDED, suspension, m2.atDay(1), m2.atDay(1), m2.atEndOfMonth()));

        // the ledger is never rewritten: the ACCRUE rows stay, corrections are ADJUST rows with a reason
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.leave_balance_ledger where tenant_id = ? and employment_id = ?
                   and txn_type = 'ACCRUE'""", Integer.class, w.tenant(), w.e())).isEqualTo(3);
        assertThat(booked(w, m1)).isEqualByComparingTo(a1);
        assertThat(booked(w, m2)).isEqualByComparingTo(BigDecimal.ZERO);
        Map<String, Object> fix = ADMIN.queryForMap("""
                select quantity, txn_date, reason, source from att.leave_balance_ledger
                 where tenant_id = ? and employment_id = ? and txn_type = 'ADJUST' and ref_type = 'ACCRUAL_RECALC'
                   and accrual_month = ?""", w.tenant(), w.e(), m2.atDay(1));
        assertThat((BigDecimal) fix.get("quantity")).isEqualByComparingTo(a2.negate());
        // m2 is in a LOCKED period: the correction is dated today (current period), never back in the locked one
        assertThat(fix.get("txn_date").toString()).isEqualTo(clock.today().toString());
        assertThat((String) fix.get("reason")).contains(m2.toString()).contains("[verify-legal]");
        assertThat(fix).containsEntry("source", "SYSTEM");
        if (m1.getYear() == m3.getYear()) {
            // m3 is now the 2nd counted month of the year after m1, the step m2 had before (same leave year)
            assertThat(booked(w, m3)).isEqualByComparingTo(a2);
            // and its correction stays in m3 (no period there)
            assertThat(ADMIN.queryForObject("""
                    select txn_date from att.leave_balance_ledger where tenant_id = ? and employment_id = ?
                       and ref_type = 'ACCRUAL_RECALC' and accrual_month = ?""", LocalDate.class, w.tenant(), w.e(),
                    m3.atDay(1))).isEqualTo(m3.atEndOfMonth());
        }
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'ACCRUAL_RECOMPUTE'""",
                Integer.class, w.tenant())).isPositive();

        // idempotent: nothing more to correct for the same facts
        assertThat(call(w, () -> balances.recomputeAccrual(w.e(), m1.atDay(1), null))).isZero();

        // the suspension ends after one day: m2 earns leave again (ND145 half-month) and m3 returns to its step
        publish(w, suspension(w, ContractEvents.RESUMED, suspension, m2.atDay(2), m2.atDay(1), m2.atDay(1)));
        assertThat(booked(w, m2)).isEqualByComparingTo(a2);
        assertThat(booked(w, m3)).isEqualByComparingTo(a3);
        assertThat(booked(w, m1)).isEqualByComparingTo(a1);
    }
}
