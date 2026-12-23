package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.AttendanceLegalParameters;
import vn.yourhrm.attendance.internal.application.schedule.AssignmentProjection;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * T&amp;A Phase 2 scheduling (Dev1 ta-p2): day swaps with make-up days (BR-ATT-004), rosters with validation and
 * publication (BR-ATT-017/018) and shift swaps between colleagues (BR-ATT-019).
 */
class SchedulingP2IT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final String ANCHOR = "2027-01-04"; // a Monday
    static final String LUNCH = "{\"start\":\"12:00\",\"end\":\"13:00\"}";

    @Autowired
    AssignmentProjection projection;

    record World(UUID tenant, TestUser admin, UUID le, UUID orgUnit) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID role = FIX.role(tenant, "TA_ADMIN", false, AttendancePermissions.SCHEDULE_CONFIG_VIEW,
                AttendancePermissions.SCHEDULE_CONFIG_UPDATE, AttendancePermissions.SCHEDULE_ASSIGNMENT_VIEW,
                AttendancePermissions.SCHEDULE_ASSIGNMENT_UPDATE, AttendancePermissions.DAY_SWAP_VIEW,
                AttendancePermissions.DAY_SWAP_UPDATE, AttendancePermissions.ROSTER_VIEW,
                AttendancePermissions.ROSTER_UPDATE, AttendancePermissions.ROSTER_PUBLISH,
                AttendancePermissions.SHIFT_SWAP_VIEW);
        TestUser admin = FIX.user(tenant, "ta-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.BREAK_DUE_AFTER_MIN, 360);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.BREAK_MIN_DAY, 30);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.BREAK_MIN_NIGHT, 45);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.MAX_NORMAL_HOURS_DAY, 8);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.MAX_NORMAL_HOURS_WEEK, 48);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.NIGHT_START, "22:00");
        TestLegalParameters.define(tenant, AttendanceLegalParameters.NIGHT_END, "06:00");
        return new World(tenant, admin, FIX.legalEntity(tenant, "LE1"), Ids.newId());
    }

    ResultActions postJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    UUID shift(World w, String code, String start, String end, String breaks) throws Exception {
        return UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/shifts", """
                {"code":"%s","nameVi":"Ca %s","startTime":"%s","endTime":"%s","breaks":[%s]}"""
                .formatted(code, code, start, end, breaks)).andExpect(status().isCreated())), "$.shift.id"));
    }

    static String days(String... kinds) {
        return IntStream.range(0, kinds.length).mapToObj(i -> {
            String k = kinds[i];
            return "REST".equals(k) || "OFF".equals(k)
                    ? "{\"dayIndex\":%d,\"dayKind\":\"%s\"}".formatted(i, k)
                    : "{\"dayIndex\":%d,\"dayKind\":\"WORK\",\"shiftCode\":\"%s\"}".formatted(i, k);
        }).collect(Collectors.joining(",", "[", "]"));
    }

    UUID pattern(World w, String code, String... kinds) throws Exception {
        return UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/schedule-patterns", """
                {"code":"%s","nameVi":"Lịch %s","cycleLengthDays":%d,"anchorDate":"%s","days":%s}"""
                .formatted(code, code, kinds.length, ANCHOR, days(kinds))).andExpect(status().isCreated())),
                "$.pattern.id"));
    }

    /** An employment with one assignment line from 2027-01-01 on {@code pattern}, category as given. */
    UUID employee(World w, UUID location, String category, UUID pattern) throws Exception {
        UUID e = Ids.newId();
        UUID key = Ids.newId();
        TenantContext ctx = new TenantContext(w.tenant(), w.admin().userId(), w.admin().identityId().toString(),
                "it", "vi");
        TenantContext.runWith(ctx, () -> projection.apply(new LineVersion(Ids.newId(), key, e, Ids.newId(),
                "PRIMARY", w.le(), w.orgUnit(), null, null, location, null, null, category, "FULL_TIME",
                BigDecimal.ONE, LocalDate.parse("2027-01-01"), null), false));
        postJson(w.admin(), "/employments/" + e + "/schedule-assignments", """
                {"assignmentKey":"%s","patternId":"%s","validFrom":"2027-01-01"}""".formatted(key, pattern))
                .andExpect(status().isCreated());
        return e;
    }

    String plan(World w, UUID employment, String from, String to) throws Exception {
        return body(mvc.perform(get(BASE + "/employments/" + employment + "/work-plan").with(as(w.admin()))
                .param("from", from).param("to", to)).andExpect(status().isOk()));
    }

    static void period(World w, String start, String end, String status) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into att.attendance_period (tenant_id, id, legal_entity_id, pay_group_id, period_start,
                       period_end, std_day_method)
                values (?, ?, ?, ?, ?::date, ?::date, 'SCHEDULE_DAYS')""", w.tenant(), id, w.le(), Ids.newId(), start,
                end);
        if (!"OPEN".equals(status)) {
            ADMIN.update("update att.attendance_period set status = 'CLOSED', current_version = 1 where id = ?", id);
        }
    }

    // ============================================================================================ BR-ATT-004

    @Test
    void aDaySwapMovesAWorkingDayToTheMakeUpDayForTheEmployeesItCovers() throws Exception {
        World w = world("att-p2-dayswap");
        shift(w, "OFFICE", "08:00", "17:00", LUNCH);
        UUID p5 = pattern(w, "P5", "OFFICE", "OFFICE", "OFFICE", "OFFICE", "OFFICE", "OFF", "REST");
        UUID staff = employee(w, null, "STAFF", p5);
        UUID worker = employee(w, null, "WORKER", p5);

        // Friday 30 April off, Saturday 24 April worked instead; for STAFF only
        String swap = body(postJson(w.admin(), "/day-swaps", """
                {"legalEntityId":"%s","employeeCategoryCode":"staff","offDate":"2027-04-30","workDate":"2027-04-24",
                 "nameVi":"Hoán đổi 30/4","reasonText":"Nghỉ liền dịp 30/4"}""".formatted(w.le()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.employeeCategoryCode").value("STAFF")));
        String sp = plan(w, staff, "2027-04-24", "2027-04-30");
        assertThat((String) JsonPath.read(sp, "$[0].dayKind")).isEqualTo("WORK");
        assertThat((String) JsonPath.read(sp, "$[0].shiftCode")).isEqualTo("OFFICE");
        assertThat((String) JsonPath.read(sp, "$[0].planSource")).isEqualTo("SWAP_WORK");
        assertThat((String) JsonPath.read(sp, "$[6].dayKind")).isEqualTo("OFF");
        assertThat((String) JsonPath.read(sp, "$[6].planSource")).isEqualTo("SWAP_OFF");
        assertThat((Boolean) JsonPath.read(sp, "$[6].workingDay")).isFalse();
        String wp = plan(w, worker, "2027-04-24", "2027-04-30");
        assertThat((String) JsonPath.read(wp, "$[0].dayKind")).isEqualTo("OFF");
        assertThat((String) JsonPath.read(wp, "$[6].planSource")).isEqualTo("PATTERN");

        // pay-neutral: the scheduled days of April are the same with or without the swap
        for (UUID e : List.of(staff, worker)) {
            mvc.perform(get(BASE + "/employments/" + e + "/standard-days/preview").with(as(w.admin()))
                    .param("from", "2027-04-01").param("to", "2027-04-30").param("method", "SCHEDULE_DAYS"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.periodStdDays").value(22));
        }

        // the same date cannot be used twice in the same scope; dates in a CLOSED period are refused
        postJson(w.admin(), "/day-swaps", """
                {"legalEntityId":"%s","employeeCategoryCode":"STAFF","offDate":"2027-04-24","workDate":"2027-05-08",
                 "nameVi":"x","reasonText":"x"}""".formatted(w.le()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("day-swap-overlap"));
        period(w, "2027-03-01", "2027-03-31", "CLOSED");
        postJson(w.admin(), "/day-swaps", """
                {"legalEntityId":"%s","offDate":"2027-03-05","workDate":"2027-03-13","nameVi":"x","reasonText":"x"}"""
                .formatted(w.le())).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("period-closed"));

        // cancelled: the pattern applies again
        postJson(w.admin(), "/day-swaps/" + JsonPath.read(swap, "$.id") + "/cancel",
                "{\"reason\":\"Đổi kế hoạch\",\"version\":0}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat((String) JsonPath.read(plan(w, staff, "2027-04-30", "2027-04-30"), "$[0].dayKind"))
                .isEqualTo("WORK");
        mvc.perform(get(BASE + "/day-swaps").with(as(w.admin())).param("legalEntityId", w.le().toString())
                .param("from", "2027-04-01").param("to", "2027-04-30").param("includeCancelled", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].cancelReason").value("Đổi kế hoạch"));
        assertThat(ADMIN.queryForObject("select count(*) from att.outbox_event where tenant_id = ? and event_type = ?",
                Integer.class, w.tenant(), "att.DaySwapChanged")).isEqualTo(2);
    }

    // ============================================================================================ BR-ATT-017/018

    ResultActions putJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(BASE + path)
                .with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    int rosterVersion(World w, String id) throws Exception {
        return JsonPath.read(body(mvc.perform(get(BASE + "/rosters/" + id).with(as(w.admin())))
                .andExpect(status().isOk())), "$.roster.version");
    }

    @Test
    void aRosterIsFilledValidatedPublishedCopiedAndCancelled() throws Exception {
        World w = world("att-p2-roster");
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.REST_MIN_BETWEEN_SHIFTS_HOURS, 12);
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.REST_WEEKLY_MIN_HOURS, 24);
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.REST_MONTHLY_AVG_MIN_DAYS, 4);
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.MAX_NORMAL_HOURS_DAY_WEEKLY, 10);
        shift(w, "DAY", "08:00", "17:00", LUNCH);
        shift(w, "NIGHT", "22:00", "06:00", "{\"start\":\"02:00\",\"end\":\"02:45\"}");
        UUID p5 = pattern(w, "P5D", "DAY", "DAY", "DAY", "DAY", "DAY", "OFF", "REST");
        UUID a = employee(w, null, "WORKER", p5);
        UUID b = employee(w, null, "WORKER", p5);

        String created = body(postJson(w.admin(), "/rosters", """
                {"legalEntityId":"%s","orgUnitId":"%s","periodStart":"2027-02-01","periodEnd":"2027-02-14",
                 "name":"Phân ca tháng 2"}""".formatted(w.le(), w.orgUnit())).andExpect(status().isCreated())
                .andExpect(jsonPath("$.roster.status").value("DRAFT")));
        String id = JsonPath.read(created, "$.roster.id");
        // longer than 63 days is refused
        postJson(w.admin(), "/rosters", """
                {"legalEntityId":"%s","orgUnitId":"%s","periodStart":"2027-02-01","periodEnd":"2027-04-30",
                 "name":"x"}""".formatted(w.le(), w.orgUnit())).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("roster-too-long"));

        // fill from the patterns: 14 lines per employee
        String filled = body(postJson(w.admin(), "/rosters/" + id + "/fill", "{\"version\":0}")
                .andExpect(status().isOk()));
        assertThat((List<?>) JsonPath.read(filled, "$.lines")).hasSize(28);
        assertThat((List<String>) JsonPath.read(filled, "$.lines[?(@.workDate=='2027-02-06')].dayKind"))
                .containsOnly("OFF");

        // a night shift on Monday then the day shift on Tuesday: 2 h of rest
        int v = rosterVersion(w, id);
        putJson(w.admin(), "/rosters/" + id + "/lines", """
                {"version":%d,"lines":[{"employmentId":"%s","workDate":"2027-02-01","dayKind":"WORK",
                 "shiftCode":"night","note":"Thiếu người ca đêm"}]}""".formatted(v, a)).andExpect(status().isOk());
        String validation = body(postJson(w.admin(), "/rosters/" + id + "/validate", "{}")
                .andExpect(status().isOk()));
        assertThat((List<String>) JsonPath.read(validation, "$.findings[?(@.severity=='BLOCKING')].code"))
                .contains("rest-between-shifts");
        assertThat((Integer) JsonPath.read(validation, "$.blockingCount")).isPositive();

        v = rosterVersion(w, id);
        postJson(w.admin(), "/rosters/" + id + "/publish", "{\"version\":%d}".formatted(v))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("roster-invalid"))
                .andExpect(jsonPath("$.findings[0].code").exists());
        // an override needs att.roster.override
        postJson(w.admin(), "/rosters/" + id + "/publish",
                "{\"version\":%d,\"overrideReason\":\"Khẩn cấp\"}".formatted(v)).andExpect(status().isForbidden());

        // corrected: Tuesday off after the night
        putJson(w.admin(), "/rosters/" + id + "/lines", """
                {"version":%d,"lines":[{"employmentId":"%s","workDate":"2027-02-02","dayKind":"OFF"}]}"""
                .formatted(v, a)).andExpect(status().isOk());
        v = rosterVersion(w, id);
        postJson(w.admin(), "/rosters/" + id + "/publish", "{\"version\":%d}".formatted(v))
                .andExpect(status().isOk()).andExpect(jsonPath("$.roster.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.roster.blockingCount").value(0));
        String pa = plan(w, a, "2027-02-01", "2027-02-02");
        assertThat((String) JsonPath.read(pa, "$[0].shiftCode")).isEqualTo("NIGHT");
        assertThat((String) JsonPath.read(pa, "$[0].planSource")).isEqualTo("ROSTER");
        assertThat((String) JsonPath.read(pa, "$[1].dayKind")).isEqualTo("OFF");
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.outbox_event where tenant_id = ? and event_type = 'att.PlannedDaysChanged'
                   and payload ->> 'cause' = 'ROSTER_PUBLISHED'""", Integer.class, w.tenant())).isEqualTo(2);

        // a published line changes on an open day: line_version goes up, an event for that employment only
        v = rosterVersion(w, id);
        String changed = body(putJson(w.admin(), "/rosters/" + id + "/lines", """
                {"version":%d,"lines":[{"employmentId":"%s","workDate":"2027-02-03","dayKind":"OFF"}]}"""
                .formatted(v, b)).andExpect(status().isOk()));
        assertThat((List<Integer>) JsonPath.read(changed,
                "$.lines[?(@.workDate=='2027-02-03' && @.employmentId=='%s')].lineVersion".formatted(b)))
                .containsExactly(2);
        assertThat((String) JsonPath.read(plan(w, b, "2027-02-03", "2027-02-03"), "$[0].dayKind")).isEqualTo("OFF");

        // a second roster with a line for the same day cannot be published
        String other = JsonPath.read(body(postJson(w.admin(), "/rosters", """
                {"legalEntityId":"%s","orgUnitId":"%s","periodStart":"2027-02-10","periodEnd":"2027-02-20",
                 "name":"Trùng"}""".formatted(w.le(), w.orgUnit())).andExpect(status().isCreated())), "$.roster.id");
        putJson(w.admin(), "/rosters/" + other + "/lines", """
                {"version":0,"lines":[{"employmentId":"%s","workDate":"2027-02-12","shiftCode":"DAY"}]}"""
                .formatted(a)).andExpect(status().isOk());
        postJson(w.admin(), "/rosters/" + other + "/publish", "{\"version\":1}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("roster-overlap"));

        // copied two weeks later: same lines moved by 14 days, a new draft
        String copy = body(postJson(w.admin(), "/rosters/" + id + "/copy", """
                {"periodStart":"2027-02-15"}""").andExpect(status().isCreated()));
        assertThat((String) JsonPath.read(copy, "$.roster.roster.periodEnd")).isEqualTo("2027-02-28");
        assertThat((String) JsonPath.read(copy, "$.roster.roster.status")).isEqualTo("DRAFT");
        assertThat((Integer) JsonPath.read(copy, "$.copiedLines")).isEqualTo(28);
        assertThat((List<String>) JsonPath.read(copy,
                "$.roster.lines[?(@.workDate=='2027-02-15' && @.employmentId=='%s')].shiftCode".formatted(a)))
                .containsExactly("NIGHT");

        // cancelled: the pattern applies again, and a day in a CLOSED period refuses the cancellation
        v = rosterVersion(w, id);
        postJson(w.admin(), "/rosters/" + id + "/cancel", "{\"version\":%d,\"reason\":\"Lập lại\"}".formatted(v))
                .andExpect(status().isOk()).andExpect(jsonPath("$.roster.status").value("CANCELLED"));
        assertThat((String) JsonPath.read(plan(w, a, "2027-02-01", "2027-02-01"), "$[0].shiftCode"))
                .isEqualTo("DAY");
        mvc.perform(get(BASE + "/rosters").with(as(w.admin())).param("orgUnitId", w.orgUnit().toString())
                .param("from", "2027-02-01").param("to", "2027-02-28")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void validationFlagsNightShiftsOfProtectedWorkersAndDaysOutsideTheEmployment() throws Exception {
        World w = world("att-p2-roster-protected");
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.NIGHT_PROTECTED_RULES,
                java.util.Map.of("CHILD_UNDER_12M", "CONSENT", "PREGNANCY", "BLOCK"));
        shift(w, "DAY", "08:00", "17:00", LUNCH);
        shift(w, "NIGHT", "22:00", "06:00", "{\"start\":\"02:00\",\"end\":\"02:45\"}");
        UUID p5 = pattern(w, "P5N", "DAY", "DAY", "DAY", "DAY", "DAY", "OFF", "REST");
        UUID c = employee(w, null, "WORKER", p5);
        UUID person = Ids.newId();
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       termination_date, status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, '2027-01-01', '2027-02-10', 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                w.tenant(), c, person, w.le(), Ids.newId());
        ADMIN.update("""
                insert into att.ext_hr_special_status (tenant_id, source_record_id, person_id, protection_type,
                       valid_from, source_event_id, source_version)
                values (?, ?, ?, 'CHILD_UNDER_12M', '2026-10-01', ?, 1)""", w.tenant(), Ids.newId(), person, Ids.newId());

        String id = JsonPath.read(body(postJson(w.admin(), "/rosters", """
                {"legalEntityId":"%s","orgUnitId":"%s","periodStart":"2027-02-01","periodEnd":"2027-02-14",
                 "name":"Ca đêm"}""".formatted(w.le(), w.orgUnit())).andExpect(status().isCreated())), "$.roster.id");
        putJson(w.admin(), "/rosters/" + id + "/lines", """
                {"version":0,"lines":[{"employmentId":"%s","workDate":"2027-02-03","shiftCode":"NIGHT"},
                 {"employmentId":"%s","workDate":"2027-02-12","shiftCode":"DAY"}]}""".formatted(c, c))
                .andExpect(status().isOk());
        String v1 = body(postJson(w.admin(), "/rosters/" + id + "/validate", "{}").andExpect(status().isOk()));
        assertThat((List<String>) JsonPath.read(v1, "$.findings[?(@.workDate=='2027-02-03')].code"))
                .contains("protected-night-consent");
        assertThat((List<String>) JsonPath.read(v1, "$.findings[?(@.code=='protected-night-consent')].severity"))
                .containsOnly("WARNING");
        assertThat((List<String>) JsonPath.read(v1, "$.findings[?(@.workDate=='2027-02-12')].code"))
                .contains("not-employed");
        // the message never names the protection
        assertThat(v1).doesNotContain("CHILD_UNDER_12M");

        ADMIN.update("""
                insert into att.ext_hr_special_status (tenant_id, source_record_id, person_id, protection_type,
                       valid_from, source_event_id, source_version)
                values (?, ?, ?, 'PREGNANCY', '2027-01-15', ?, 1)""", w.tenant(), Ids.newId(), person, Ids.newId());
        String v2 = body(postJson(w.admin(), "/rosters/" + id + "/validate", "{}").andExpect(status().isOk()));
        assertThat((List<String>) JsonPath.read(v2, "$.findings[?(@.code=='protected-night-shift')].severity"))
                .containsOnly("BLOCKING");
        assertThat(v2).doesNotContain("PREGNANCY");
    }

    // ============================================================================================ BR-ATT-019

    /** A login linked to the employment with {@code att.shift_swap.request} (scope SELF). */
    TestUser essUser(World w, UUID employment) {
        UUID person = Ids.newId();
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, '2026-01-01', 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                w.tenant(), employment, person, w.le(), Ids.newId());
        UUID role = FIX.role(w.tenant(), "ESS_" + employment.toString().substring(24), false,
                AttendancePermissions.SHIFT_SWAP_REQUEST);
        TestUser u = FIX.user(w.tenant(), "e-" + employment.toString().substring(24) + "@test.local");
        FIX.assign(u, role, "SELF", List.of(), true, TestFixtures.EPOCH, null);
        ADMIN.update("update core.user_account set employment_id = ?, person_id = ? where id = ?", employment, person,
                u.userId());
        return u;
    }

    static UUID task(UUID subjectId) {
        return ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subjectId);
    }

    static int notifications(World w, TestUser to, String eventCode) {
        return ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and recipient_user_id = ?
                   and event_code = ?""", Integer.class, w.tenant(), to.userId(), eventCode);
    }

    @Test
    void colleaguesSwapShiftsWithBothConsentsAndTheShiftLeadsApproval() throws Exception {
        World base = world("att-p2-shiftswap");
        TestFixtures.OrgUnit unit = FIX.orgUnit(base.tenant(), "OPS", null, base.le(), null, TestFixtures.EPOCH, null);
        World w = new World(base.tenant(), base.admin(), base.le(), unit.id());
        TestUser lead = FIX.user(w.tenant(), "lead-" + w.tenant().toString().substring(24) + "@test.local");
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?", lead.userId(),
                unit.id());
        shift(w, "DAY", "08:00", "17:00", LUNCH);
        UUID p5 = pattern(w, "P5S", "DAY", "DAY", "DAY", "DAY", "DAY", "OFF", "REST");
        UUID a = employee(w, null, "WORKER", p5);
        UUID b = employee(w, null, "WORKER", p5);
        TestUser ua = essUser(w, a);
        TestUser ub = essUser(w, b);

        LocalDate mon = LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(14)
                .with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        LocalDate tue = mon.plusDays(1);
        LocalDate sat = mon.plusDays(5);
        String id = JsonPath.read(body(postJson(w.admin(), "/rosters", """
                {"legalEntityId":"%s","orgUnitId":"%s","periodStart":"%s","periodEnd":"%s","name":"Tuần"}"""
                .formatted(w.le(), w.orgUnit(), mon, mon.plusDays(6))).andExpect(status().isCreated())), "$.roster.id");
        postJson(w.admin(), "/rosters/" + id + "/fill", "{\"version\":0}").andExpect(status().isOk());
        // B is off on Tuesday and works on Saturday
        putJson(w.admin(), "/rosters/" + id + "/lines", """
                {"version":1,"lines":[{"employmentId":"%s","workDate":"%s","dayKind":"OFF"},
                 {"employmentId":"%s","workDate":"%s","shiftCode":"DAY"}]}""".formatted(b, tue, b, sat))
                .andExpect(status().isOk());
        postJson(w.admin(), "/rosters/" + id + "/publish", "{\"version\":2}").andExpect(status().isOk());

        // A sees B as a colleague working on Saturday
        String cands = body(mvc.perform(get(BASE + "/me/shift-swaps/candidates").with(as(ua))
                .param("date", sat.toString())).andExpect(status().isOk()));
        assertThat((List<String>) JsonPath.read(cands, "$[?(@.employmentId=='%s')].shiftCode".formatted(b)))
                .containsExactly("DAY");

        // A gives away Tuesday and takes B's Saturday
        String req = """
                {"requesterDate":"%s","partnerEmploymentId":"%s","partnerDate":"%s","reason":"Việc gia đình"}"""
                .formatted(tue, b, sat);
        String created = body(postJson(ua, "/me/shift-swaps", req).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_PARTNER"))
                .andExpect(jsonPath("$.myRole").value("REQUESTER")));
        UUID swap = UUID.fromString(JsonPath.read(created, "$.id"));
        assertThat(notifications(w, ub, "att.ShiftSwapRequested")).isEqualTo(1);
        postJson(ua, "/me/shift-swaps", req).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("shift-swap-pending"));
        // only the colleague answers
        postJson(ua, "/me/shift-swaps/" + swap + "/accept", "{}").andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/me/shift-swaps").with(as(ub))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].myRole").value("PARTNER"));

        postJson(ub, "/me/shift-swaps/" + swap + "/accept", "{\"note\":\"Đồng ý\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task(swap) + "/actions").with(as(lead))
                .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get(BASE + "/shift-swaps").with(as(w.admin())).param("from", mon.toString())
                .param("to", sat.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("APPROVED"));
        String pa = plan(w, a, tue.toString(), sat.toString());
        assertThat((String) JsonPath.read(pa, "$[0].dayKind")).isEqualTo("OFF");
        assertThat((String) JsonPath.read(pa, "$[4].shiftCode")).isEqualTo("DAY");
        String pb = plan(w, b, tue.toString(), sat.toString());
        assertThat((String) JsonPath.read(pb, "$[0].shiftCode")).isEqualTo("DAY");
        assertThat((String) JsonPath.read(pb, "$[4].dayKind")).isEqualTo("OFF");
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.outbox_event where tenant_id = ? and event_type = 'att.PlannedDaysChanged'
                   and payload ->> 'cause' = 'SHIFT_SWAP'""", Integer.class, w.tenant())).isEqualTo(2);

        // swapping back: B declines; then A asks again and cancels
        String back = """
                {"requesterDate":"%s","partnerEmploymentId":"%s","partnerDate":"%s","reason":"Đổi lại"}"""
                .formatted(sat, b, tue);
        UUID second = UUID.fromString(JsonPath.read(body(postJson(ua, "/me/shift-swaps", back)
                .andExpect(status().isCreated())), "$.id"));
        postJson(ub, "/me/shift-swaps/" + second + "/decline", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DECLINED"));
        assertThat(notifications(w, ua, "att.ShiftSwapDeclined")).isEqualTo(1);
        UUID third = UUID.fromString(JsonPath.read(body(postJson(ua, "/me/shift-swaps", back)
                .andExpect(status().isCreated())), "$.id"));
        postJson(ua, "/me/shift-swaps/" + third + "/cancel", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        // A's Monday shift cannot go to B, who already works that day (nothing to swap)
        postJson(ua, "/me/shift-swaps", """
                {"requesterDate":"%s","partnerEmploymentId":"%s","partnerDate":"%s","reason":"x"}"""
                .formatted(mon, b, mon)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("shift-swap-nothing"));
    }
}
