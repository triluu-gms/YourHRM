package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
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
 * T&amp;A Phase 2 round 2, Dev1 (decisions of 2026-12-23): weekly rest VN-05 blocks the publication of a roster
 * (D-ta-dev1-02), the per-legal-entity weekly hours regime (D-ta-dev1-08) and the swap colleagues shown by display
 * name only (D-ta-dev1-09 b).
 */
class RosterRulesR2IT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final String ANCHOR = "2027-01-04"; // a Monday
    static final String LUNCH = "{\"start\":\"12:00\",\"end\":\"13:00\"}";

    @Autowired
    AssignmentProjection projection;

    record World(UUID tenant, TestUser admin, UUID le, UUID orgUnit) {
    }

    World world(String slug, String... extraPermissions) {
        UUID tenant = FIX.tenant(slug);
        List<String> perms = new java.util.ArrayList<>(List.of(AttendancePermissions.SCHEDULE_CONFIG_VIEW,
                AttendancePermissions.SCHEDULE_CONFIG_UPDATE, AttendancePermissions.SCHEDULE_ASSIGNMENT_VIEW,
                AttendancePermissions.SCHEDULE_ASSIGNMENT_UPDATE, AttendancePermissions.ROSTER_VIEW,
                AttendancePermissions.ROSTER_UPDATE, AttendancePermissions.ROSTER_PUBLISH));
        perms.addAll(List.of(extraPermissions));
        UUID role = FIX.role(tenant, "TA_ADMIN", false, perms.toArray(String[]::new));
        TestUser admin = FIX.user(tenant, "ta-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.BREAK_DUE_AFTER_MIN, 360);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.BREAK_MIN_DAY, 30);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.BREAK_MIN_NIGHT, 45);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.MAX_NORMAL_HOURS_DAY, 8);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.MAX_NORMAL_HOURS_DAY_WEEKLY, 10);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.MAX_NORMAL_HOURS_WEEK, 48);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.NIGHT_START, "22:00");
        TestLegalParameters.define(tenant, AttendanceLegalParameters.NIGHT_END, "06:00");
        TestLegalParameters.define(tenant, AttendanceLegalParameters.REST_MIN_BETWEEN_SHIFTS_HOURS, 12);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.REST_WEEKLY_MIN_HOURS, 24);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.REST_MONTHLY_AVG_MIN_DAYS, 4);
        return new World(tenant, admin, FIX.legalEntity(tenant, "LE1"), Ids.newId());
    }

    ResultActions postJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions putJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(put(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    void shift(World w, String code, String start, String end, String breaks) throws Exception {
        postJson(w.admin(), "/shifts", """
                {"code":"%s","nameVi":"Ca %s","startTime":"%s","endTime":"%s","breaks":[%s]}"""
                .formatted(code, code, start, end, breaks)).andExpect(status().isCreated());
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

    UUID employee(World w, UUID pattern) throws Exception {
        return employee(w, pattern, null);
    }

    UUID employee(World w, UUID pattern, UUID jobTitle) throws Exception {
        UUID e = Ids.newId();
        UUID key = Ids.newId();
        TenantContext ctx = new TenantContext(w.tenant(), w.admin().userId(), w.admin().identityId().toString(),
                "it", "vi");
        TenantContext.runWith(ctx, () -> projection.apply(new LineVersion(Ids.newId(), key, e, Ids.newId(),
                "PRIMARY", w.le(), w.orgUnit(), null, jobTitle, null, null, null, "WORKER", "FULL_TIME",
                BigDecimal.ONE, LocalDate.parse("2027-01-01"), null), false));
        postJson(w.admin(), "/employments/" + e + "/schedule-assignments", """
                {"assignmentKey":"%s","patternId":"%s","validFrom":"2027-01-01"}""".formatted(key, pattern))
                .andExpect(status().isCreated());
        return e;
    }

    String roster(World w, String from, String to) throws Exception {
        String id = JsonPath.read(body(postJson(w.admin(), "/rosters", """
                {"legalEntityId":"%s","orgUnitId":"%s","periodStart":"%s","periodEnd":"%s","name":"R2"}"""
                .formatted(w.le(), w.orgUnit(), from, to)).andExpect(status().isCreated())), "$.roster.id");
        postJson(w.admin(), "/rosters/" + id + "/fill", "{\"version\":0}").andExpect(status().isOk());
        return id;
    }

    int rosterVersion(World w, String id) throws Exception {
        return JsonPath.read(body(mvc.perform(get(BASE + "/rosters/" + id).with(as(w.admin())))
                .andExpect(status().isOk())), "$.roster.version");
    }

    String validate(World w, String id) throws Exception {
        return body(postJson(w.admin(), "/rosters/" + id + "/validate", "{}").andExpect(status().isOk()));
    }

    // ============================================================================================ D-ta-dev1-02

    @Test
    void missingWeeklyRestBlocksPublicationUnlessOverriddenWithAReasonWhileRotatingPatternsOnlyWarn()
            throws Exception {
        World w = world("att-r2-vn05");
        shift(w, "DAY", "08:00", "17:00", LUNCH);
        shift(w, "SHORT", "08:00", "11:00", "");
        UUID p5 = pattern(w, "P5", "DAY", "DAY", "DAY", "DAY", "DAY", "OFF", "REST");
        UUID a = employee(w, p5);

        // a rotating pattern with 8 days in a row is still saved, with the warning only
        postJson(w.admin(), "/schedule-patterns", """
                {"code":"ROT_LONG","nameVi":"x","patternType":"ROTATING","cycleLengthDays":10,
                 "anchorDate":"2027-01-04","days":%s}""".formatted(days("SHORT", "SHORT", "SHORT", "SHORT",
                "SHORT", "SHORT", "SHORT", "SHORT", "REST", "REST")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.warnings[?(@ =~ /weekly-rest-gap.*/)]", hasSize(1)));

        // 14-day roster; A also works the first weekend: 12 days in a row (46 h that week, average of days off met)
        String id = roster(w, "2027-02-01", "2027-02-14");
        putJson(w.admin(), "/rosters/" + id + "/lines", """
                {"version":%d,"lines":[{"employmentId":"%s","workDate":"2027-02-06","shiftCode":"SHORT"},
                 {"employmentId":"%s","workDate":"2027-02-07","shiftCode":"SHORT"}]}"""
                .formatted(rosterVersion(w, id), a, a)).andExpect(status().isOk());
        String v1 = validate(w, id);
        assertThat((List<String>) JsonPath.read(v1, "$.findings[?(@.severity=='BLOCKING')].code"))
                .containsExactly("weekly-rest-missing");

        int v = rosterVersion(w, id);
        postJson(w.admin(), "/rosters/" + id + "/publish", "{\"version\":%d}".formatted(v))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("roster-invalid"))
                .andExpect(jsonPath("$.findings[?(@.code=='weekly-rest-missing')]", hasSize(1)));
        // a reason without att.roster.override is refused
        postJson(w.admin(), "/rosters/" + id + "/publish",
                "{\"version\":%d,\"overrideReason\":\"Thiếu người dịp Tết\"}".formatted(v))
                .andExpect(status().isForbidden());

        // with the override permission and a reason: published, reason and overridden rule in the audit
        TestUser lead = FIX.user(w.tenant(), "lead-" + w.tenant().toString().substring(24) + "@test.local");
        UUID overrideRole = FIX.role(w.tenant(), "ROSTER_OVERRIDE", false, AttendancePermissions.ROSTER_VIEW,
                AttendancePermissions.ROSTER_PUBLISH, AttendancePermissions.ROSTER_OVERRIDE);
        FIX.assign(lead, overrideRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        postJson(lead, "/rosters/" + id + "/publish", "{\"version\":%d}".formatted(v))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("roster-invalid"));
        postJson(lead, "/rosters/" + id + "/publish",
                "{\"version\":%d,\"overrideReason\":\"Thiếu người dịp Tết\"}".formatted(v))
                .andExpect(status().isOk()).andExpect(jsonPath("$.roster.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.roster.overrideReason").value("Thiếu người dịp Tết"));
        assertThat(ADMIN.queryForObject("""
                select change ->> 'overriddenCodes' || '|' || (change ->> 'overrideReason') from audit.audit_event
                 where tenant_id = ? and action = 'ROSTER_PUBLISHED' and object_id = ?::uuid""", String.class,
                w.tenant(), id)).isEqualTo("weekly-rest-missing|Thiếu người dịp Tết");
    }

    // ============================================================================================ D-ta-dev1-08

    @Test
    void theWeeklyHoursRegimeOfTheLegalEntityDropsTheEightHourWarningButKeepsTheTenHourBlock() throws Exception {
        World w = world("att-r2-weekly");
        shift(w, "DAY", "08:00", "17:00", LUNCH);
        shift(w, "TEN", "07:00", "18:00", LUNCH); // 10 h
        shift(w, "ELEVEN", "06:00", "18:00", LUNCH); // 11 h
        UUID p5 = pattern(w, "P5", "DAY", "DAY", "DAY", "DAY", "DAY", "OFF", "REST");
        UUID a = employee(w, p5);
        String id = roster(w, "2027-02-01", "2027-02-07");
        putJson(w.admin(), "/rosters/" + id + "/lines", """
                {"version":%d,"lines":[{"employmentId":"%s","workDate":"2027-02-01","shiftCode":"TEN"},
                 {"employmentId":"%s","workDate":"2027-02-02","shiftCode":"ELEVEN"}]}"""
                .formatted(rosterVersion(w, id), a, a)).andExpect(status().isOk());

        // default (daily regime): 10 h is a warning, 11 h blocking
        String daily = validate(w, id);
        assertThat((List<String>) JsonPath.read(daily, "$.findings[?(@.code=='day-hours-weekly-regime')].workDate"))
                .containsExactly("2027-02-01");
        assertThat((List<String>) JsonPath.read(daily, "$.findings[?(@.code=='day-hours-over-max')].severity"))
                .containsExactly("BLOCKING");

        // the legal entity counts hours per week from 2027-01-01: no warning for 10 h, 11 h still blocking
        TestUser owner = FIX.owner(w.tenant());
        mvc.perform(put("/api/v1/core/settings/att.weekly_hours_regime").with(as(owner))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"level":"LEGAL_ENTITY","legalEntityId":"%s","value":true,"validFrom":"2027-01-01"}"""
                        .formatted(w.le()))).andExpect(status().isOk());
        String weekly = validate(w, id);
        assertThat((List<?>) JsonPath.read(weekly, "$.findings[?(@.code=='day-hours-weekly-regime')]")).isEmpty();
        assertThat((List<String>) JsonPath.read(weekly, "$.findings[?(@.code=='day-hours-over-max')].workDate"))
                .containsExactly("2027-02-02");

        // another legal entity of the tenant keeps the daily regime
        mvc.perform(get("/api/v1/core/settings/att.weekly_hours_regime/resolve").with(as(owner))
                .param("legalEntityId", FIX.legalEntity(w.tenant(), "LE2").toString()).param("asOf", "2027-02-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.value").value(false));
    }

    // ============================================================================================ D-ta-dev1-09 b

    /** People's person and employment rows (name, employee number) and an ESS user for the employment. */
    TestUser essUser(World w, UUID employment, String employeeNo, String fullName) {
        UUID person = Ids.newId();
        ADMIN.update("""
                insert into hr.person (tenant_id, id, family_name, given_name, full_name)
                values (?, ?, ?, ?, ?)""", w.tenant(), person, fullName.substring(0, fullName.indexOf(' ')),
                fullName.substring(fullName.lastIndexOf(' ') + 1), fullName);
        ADMIN.update("""
                insert into hr.employment (tenant_id, id, person_id, legal_entity_id, employee_no, hire_date, status,
                       worker_category_code)
                values (?, ?, ?, ?, ?, date '2026-01-01', 'ACTIVE', 'EMPLOYEE')""", w.tenant(), employment, person,
                w.le(), employeeNo);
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

    @Test
    void swapColleaguesAreListedByDisplayNameOnlyAndOnlyWhenTheyMayTakePart() throws Exception {
        World base = world("att-r2-cands", AttendancePermissions.SHIFT_SWAP_VIEW);
        TestFixtures.OrgUnit unit = FIX.orgUnit(base.tenant(), "OPS", null, base.le(), null, TestFixtures.EPOCH, null);
        World w = new World(base.tenant(), base.admin(), base.le(), unit.id());
        shift(w, "DAY", "08:00", "17:00", LUNCH);
        UUID p5 = pattern(w, "P5", "DAY", "DAY", "DAY", "DAY", "DAY", "OFF", "REST");
        UUID cook = Ids.newId();
        UUID driver = Ids.newId();
        UUID a = employee(w, p5, cook);
        UUID b = employee(w, p5, cook);
        UUID c = employee(w, p5, driver); // another skill group (job title)
        UUID d = employee(w, p5, cook);
        UUID e = employee(w, p5, cook);
        TestUser ua = essUser(w, a, "NV00001", "Nguyễn Văn An");
        essUser(w, b, "NV00002", "Trần Thị Bình");
        essUser(w, c, "NV00003", "Lê Văn Cường");
        TestUser ud = essUser(w, d, "NV00004", "Phạm Thị Dung");
        essUser(w, e, "NV00005", "Hoàng Văn Em");

        LocalDate mon = LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(14)
                .with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        LocalDate tue = mon.plusDays(1);
        LocalDate sat = mon.plusDays(5);
        String id = roster(w, mon.toString(), mon.plusDays(6).toString());
        // B and E work on Saturday instead of Tuesday
        putJson(w.admin(), "/rosters/" + id + "/lines", """
                {"version":1,"lines":[{"employmentId":"%s","workDate":"%s","dayKind":"OFF"},
                 {"employmentId":"%s","workDate":"%s","shiftCode":"DAY"},
                 {"employmentId":"%s","workDate":"%s","dayKind":"OFF"},
                 {"employmentId":"%s","workDate":"%s","shiftCode":"DAY"}]}"""
                .formatted(b, tue, b, sat, e, tue, e, sat)).andExpect(status().isOk());
        postJson(w.admin(), "/rosters/" + id + "/publish", "{\"version\":2}").andExpect(status().isOk());
        // D already asked E for their Saturday: both are busy on that day
        postJson(ud, "/me/shift-swaps", """
                {"requesterDate":"%s","partnerEmploymentId":"%s","partnerDate":"%s","reason":"Việc riêng"}"""
                .formatted(tue, e, sat)).andExpect(status().isCreated());

        String cands = body(mvc.perform(get(BASE + "/me/shift-swaps/candidates").with(as(ua))
                .param("date", sat.toString())).andExpect(status().isOk()));
        assertThat((List<String>) JsonPath.read(cands, "$[*].employmentId")).containsExactly(b.toString());
        assertThat((List<String>) JsonPath.read(cands, "$[*].displayName")).containsExactly("Trần Thị Bình");
        assertThat(cands).doesNotContain("NV0000", "employeeLabel", "employeeNo");

        // the employee's own requests show names only; the shift lead's list keeps the employee number
        String mine = body(mvc.perform(get(BASE + "/me/shift-swaps").with(as(ud))).andExpect(status().isOk()));
        assertThat((List<String>) JsonPath.read(mine, "$[*].partnerLabel")).containsExactly("Hoàng Văn Em");
        assertThat(mine).doesNotContain("NV0000");
        mvc.perform(get(BASE + "/shift-swaps").with(as(w.admin())).param("from", mon.toString())
                .param("to", sat.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].partnerLabel").value("NV00005 – Hoàng Văn Em"));
    }
}
