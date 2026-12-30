package vn.yourhrm.attendance;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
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
 * Shared world of the T&amp;A phase-2 policy and overtime tests (Dev3: BR-ATT-034, 043, 047, 050, 051, 083): a tenant
 * with one or two legal entities, a Mon-Fri 08:00-17:00 office shift (Saturday OFF, Sunday REST), the legal pack
 * values overtime needs, and an administrator with every T&amp;A permission the tests use.
 */
abstract class PolicyOvertimeP2Support extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final String ANCHOR = "2026-01-05"; // a Monday
    static final java.time.ZoneId VN = java.time.ZoneId.of("Asia/Ho_Chi_Minh");
    /** A Monday of last month: daily processing never computes days after today. */
    static final LocalDate MON = LocalDate.now(VN).minusMonths(1)
            .with(java.time.temporal.TemporalAdjusters.firstInMonth(java.time.DayOfWeek.MONDAY));

    @Autowired
    AssignmentProjection projection;

    record World(UUID tenant, UUID le, UUID le2, TestFixtures.OrgUnit unit, TestFixtures.OrgUnit unit2,
            TestUser admin, TestUser manager, TestUser owner) {
    }

    record Emp(UUID employment, UUID person) {
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        TestFixtures.OrgUnit unit = FIX.orgUnit(tenant, "OPS", null, le, null, TestFixtures.EPOCH, null);
        TestFixtures.OrgUnit unit2 = FIX.orgUnit(tenant, "OPS2", null, le2, null, TestFixtures.EPOCH, null);
        String suffix = tenant.toString().substring(24);
        TestUser manager = FIX.user(tenant, "mgr-" + suffix + "@test.local");
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id in (?, ?)",
                manager.userId(), unit.id(), unit2.id());
        UUID role = FIX.role(tenant, "TA_ADMIN", false, AttendancePermissions.SCHEDULE_CONFIG_VIEW,
                AttendancePermissions.SCHEDULE_CONFIG_UPDATE, AttendancePermissions.SCHEDULE_ASSIGNMENT_VIEW,
                AttendancePermissions.SCHEDULE_ASSIGNMENT_UPDATE, AttendancePermissions.HOLIDAY_CALENDAR_VIEW,
                AttendancePermissions.HOLIDAY_CALENDAR_UPDATE, AttendancePermissions.OVERTIME_VIEW,
                AttendancePermissions.OVERTIME_REQUEST, AttendancePermissions.OVERTIME_CONSENT,
                AttendancePermissions.OVERTIME_CAP_OVERRIDE, AttendancePermissions.POLICY_VIEW,
                AttendancePermissions.POLICY_UPDATE, AttendancePermissions.TOIL_VIEW,
                AttendancePermissions.TOIL_MANAGE, AttendancePermissions.TIMESHEET_VIEW,
                AttendancePermissions.TIMESHEET_UPDATE, AttendancePermissions.PUNCH_VIEW,
                AttendancePermissions.LEAVE_TYPE_VIEW, AttendancePermissions.LEAVE_TYPE_UPDATE,
                AttendancePermissions.LEAVE_REQUEST_VIEW, AttendancePermissions.LEAVE_REQUEST_CREATE,
                AttendancePermissions.LEAVE_REQUEST_MANAGE, AttendancePermissions.LEAVE_BALANCE_VIEW);
        TestUser admin = FIX.user(tenant, "ta-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        for (Map.Entry<String, Object> p : Map.<String, Object>of(
                AttendanceLegalParameters.BREAK_DUE_AFTER_MIN, 360, AttendanceLegalParameters.BREAK_MIN_DAY, 30,
                AttendanceLegalParameters.BREAK_MIN_NIGHT, 45, AttendanceLegalParameters.MAX_NORMAL_HOURS_DAY, 8,
                AttendanceLegalParameters.MAX_NORMAL_HOURS_WEEK, 48, AttendanceLegalParameters.NIGHT_START, "22:00",
                AttendanceLegalParameters.NIGHT_END, "06:00",
                AttendanceLegalParameters.OT_MAX_DAY_TOTAL_HOURS, 12,
                AttendanceLegalParameters.OT_MAX_DAY_OFF_HOURS, 12,
                AttendanceLegalParameters.OT_MAX_MONTH_HOURS, 40).entrySet()) {
            TestLegalParameters.define(tenant, p.getKey(), p.getValue());
        }
        TestLegalParameters.define(tenant, AttendanceLegalParameters.OT_MAX_YEAR_HOURS, 200);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.OT_MAX_YEAR_EXTENDED_HOURS, 300);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.OT_PROTECTED_RULES, Map.of("PREGNANCY", "BLOCK",
                "CHILD_UNDER_12M", "CONSENT", "MINOR", "BLOCK", "DISABILITY", "CONSENT", "ELDERLY_WORKER", "ALLOW",
                "HAZARDOUS_JOB", "ALLOW"));
        World w = new World(tenant, le, le2, unit, unit2, admin, manager, FIX.owner(tenant));

        postJson(admin, "/shifts", """
                {"code":"OFFICE","nameVi":"Ca hành chính","startTime":"08:00","endTime":"17:00",
                 "breaks":[{"start":"12:00","end":"13:00"}]}""").andExpect(status().isCreated());
        String days = "[" + java.util.stream.IntStream.range(0, 7).mapToObj(i -> i < 5
                ? "{\"dayIndex\":%d,\"dayKind\":\"WORK\",\"shiftCode\":\"OFFICE\"}".formatted(i)
                : "{\"dayIndex\":%d,\"dayKind\":\"%s\"}".formatted(i, i == 5 ? "OFF" : "REST"))
                .collect(Collectors.joining(",")) + "]";
        UUID pattern = UUID.fromString(JsonPath.read(body(postJson(admin, "/schedule-patterns", """
                {"code":"P5","nameVi":"5 ngày","cycleLengthDays":7,"anchorDate":"%s","days":%s}"""
                .formatted(ANCHOR, days)).andExpect(status().isCreated())), "$.pattern.id"));
        for (UUID l : List.of(le, le2)) {
            postJson(admin, "/schedule-rules", """
                    {"code":"LE%s","priority":10,"legalEntityId":"%s","patternId":"%s","validFrom":"2026-01-01"}"""
                    .formatted(l.toString().substring(30), l, pattern)).andExpect(status().isCreated());
        }
        return w;
    }

    Emp employee(World w) {
        return employee(w, Ids.newId(), w.le(), w.unit().id(), "STAFF");
    }

    /** An employment of {@code person} in a legal entity (a second one = concurrent employment, BR-ATT-047). */
    Emp employee(World w, UUID person, UUID le, UUID orgUnit, String category) {
        UUID e = Ids.newId();
        TenantContext.runWith(ctx(w), () -> projection.apply(new LineVersion(Ids.newId(), Ids.newId(), e, person,
                "PRIMARY", le, orgUnit, null, null, null, null, null, category, "FULL_TIME", BigDecimal.ONE,
                LocalDate.parse("2026-01-01"), null), false));
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, date '2026-01-01', 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                w.tenant(), e, person, le, Ids.newId());
        return new Emp(e, person);
    }

    TenantContext ctx(World w) {
        return new TenantContext(w.tenant(), w.admin().userId(), w.admin().identityId().toString(), "it", "vi");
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

    static UUID id(ResultActions r, String path) throws Exception {
        return UUID.fromString(JsonPath.read(body(r), path));
    }

    /** Creates a policy set and returns its id. */
    UUID policySet(World w, String kind, String code, String rulesJson) throws Exception {
        return id(postJson(w.admin(), "/policy-sets", """
                {"policyKind":"%s","code":"%s","nameVi":"%s","rules":%s}""".formatted(kind, code, code, rulesJson))
                .andExpect(status().isCreated()), "$.id");
    }

    /** Assigns a policy set; {@code target} is the JSON fields of the target, e.g. {@code "targetType":"TENANT"}. */
    ResultActions assign(World w, String kind, UUID set, String target, String from, String to) throws Exception {
        return postJson(w.admin(), "/policy-assignments", """
                {"policyKind":"%s","policySetId":"%s",%s,"validFrom":"%s"%s}""".formatted(kind, set, target, from,
                to == null ? "" : ",\"validTo\":\"" + to + "\""));
    }

    ResultActions request(World w, UUID employment, String date, String start, String end, String extra)
            throws Exception {
        return postJson(w.admin(), "/overtime-requests", """
                {"employmentIds":["%s"],"workDate":"%s","startTime":"%s","endTime":"%s","reason":"Đơn hàng gấp"%s}"""
                .formatted(employment, date, start, end, extra.isEmpty() ? "" : "," + extra));
    }

    static final String PAPER = "\"consent\":true,\"consentMethod\":\"PAPER\",\"submit\":true";

    void decide(TestUser approver, UUID subjectId, String action) throws Exception {
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subjectId);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"" + action + "\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
    }

    void punch(World w, Emp e, LocalDate d, String hhmm, String dir) {
        java.time.LocalDateTime local = java.time.LocalDateTime.of(d, java.time.LocalTime.parse(hhmm));
        ADMIN.update("""
                insert into att.raw_punch (tenant_id, work_date_hint, punch_at, local_ts, tz_name, source,
                       terminal_code, enrol_id, direction, dedup_key, import_job_id, employment_id, legal_entity_id,
                       validation_status)
                values (?, ?, ?, ?, 'Asia/Ho_Chi_Minh', 'IMPORT', 'T01', '101', ?, ?, ?, ?, ?, 'VALID')""",
                w.tenant(), d, java.sql.Timestamp.from(local.atZone(VN).toInstant()), local, dir,
                UUID.randomUUID().toString(), Ids.newId(), e.employment(), w.le());
    }

    ResultActions recompute(World w, Emp e, LocalDate from, LocalDate to) throws Exception {
        return postJson(w.admin(), "/timesheets/recompute", """
                {"employmentIds":["%s"],"from":"%s","to":"%s"}""".formatted(e.employment(), from, to));
    }

    Map<String, Object> day(Emp e, LocalDate d) {
        return ADMIN.queryForMap("""
                select day_status, primary_code, codes::text as codes, late_min, early_min, day_value,
                       exceptions::text as exceptions, calc_version
                  from att.daily_timesheet where employment_id = ? and work_date = ?""", e.employment(), d);
    }

    void setting(World w, String key, String json) throws Exception {
        mvc.perform(put("/api/v1/core/settings/" + key).with(as(w.owner())).contentType(MediaType.APPLICATION_JSON)
                .content(json)).andExpect(status().isOk());
    }

    // Dev3 ta-p2-r2 (D-ta-dev3-04): collective overtime agreement of a legal entity
    static final byte[] AGREEMENT_PDF = "%PDF-1.7\n1 0 obj << >> endobj\n%%EOF"
            .getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    /** Uploads the signed agreement through Core's document service (type ATT_OT_AGREEMENT, owner = the LE). */
    UUID agreementFile(World w, UUID le) throws Exception {
        return id(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .multipart("/api/v1/core/documents")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "thoa-thuan-lam-them.pdf",
                                "application/pdf", AGREEMENT_PDF))
                        .param("documentTypeCode", "ATT_OT_AGREEMENT").param("ownerEntityId", le.toString())
                        .with(as(w.admin())))
                .andExpect(status().isCreated()), "$.id");
    }

    /** Records a collective overtime agreement of {@code le} in force from {@code from}. */
    ResultActions otAgreement(World w, UUID le, String from, String to) throws Exception {
        return postJson(w.admin(), "/legal-entities/" + le + "/ot-agreements", """
                {"referenceNo":"TT-LTG-01/2026","documentId":"%s","validFrom":"%s"%s}""".formatted(
                agreementFile(w, le), from, to == null ? "" : ",\"validTo\":\"" + to + "\""));
    }
    // end Dev3 ta-p2-r2
}
