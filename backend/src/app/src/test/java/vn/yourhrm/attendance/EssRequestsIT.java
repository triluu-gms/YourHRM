package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.AttendanceLegalParameters;
import vn.yourhrm.attendance.internal.application.schedule.AssignmentProjection;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.core.api.DocumentScanResults;
import vn.yourhrm.core.api.SystemRoles;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Employee self-service requests (BRD review 2026-12-07 §3.3, Q5 default): a correction of the employee's own day
 * with an attachment through Core's workflow, the attachment also kept on the correction for HR / payroll
 * (BR-ATT-036), self-registered overtime under the same legal caps as the HR path and the employee's own consent to
 * overtime a manager planned, the planner being told of a decline (BR-ATT-040). The employee holds only the
 * derived ESS system role (scope SELF) of Core's template.
 */
class EssRequestsIT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final LocalDate TODAY = LocalDate.now(VN);
    /** A Monday of the previous month: a past working day to correct. */
    static final LocalDate MON = TODAY.minusMonths(1).withDayOfMonth(1)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    /** The first Monday of the month after next: overtime is planned for it and the 4 days after (same month). */
    static final LocalDate FUT = TODAY.plusMonths(2).withDayOfMonth(1)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    static final byte[] PDF = "%PDF-1.4\n%test\n".getBytes(StandardCharsets.US_ASCII);

    @Autowired
    AssignmentProjection projection;

    @Autowired
    SystemRoles systemRoles;

    @Autowired
    DocumentScanResults scans;

    record World(UUID tenant, UUID le, TestFixtures.OrgUnit unit, TestUser admin, TestUser manager, TestUser ess,
            UUID e, UUID other) {
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        TenantContext.callWith(new TenantContext(tenant, null, null, "t", null), systemRoles::syncSystemRoles);
        UUID le = FIX.legalEntity(tenant, "LE1");
        TestFixtures.OrgUnit unit = FIX.orgUnit(tenant, "OPS", null, le, null, TestFixtures.EPOCH, null);
        String suffix = tenant.toString().substring(24);
        TestUser manager = FIX.user(tenant, "mgr-" + suffix + "@test.local");
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?", manager.userId(),
                unit.id());
        // TA_ADMIN also approves corrections (the default step of att.ATT_CORRECTION)
        UUID role = FIX.role(tenant, "TA_ADMIN", false, AttendancePermissions.SCHEDULE_CONFIG_VIEW,
                AttendancePermissions.SCHEDULE_CONFIG_UPDATE, AttendancePermissions.SCHEDULE_ASSIGNMENT_VIEW,
                AttendancePermissions.SCHEDULE_ASSIGNMENT_UPDATE, AttendancePermissions.TIMESHEET_VIEW,
                AttendancePermissions.TIMESHEET_UPDATE, AttendancePermissions.OVERTIME_VIEW,
                AttendancePermissions.OVERTIME_REQUEST, AttendancePermissions.OVERTIME_CONSENT,
                AttendancePermissions.OVERTIME_CAP_OVERRIDE, "core.workflow.view");
        TestUser admin = FIX.user(tenant, "ta-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        for (Map.Entry<String, Object> p : Map.<String, Object>of(
                AttendanceLegalParameters.BREAK_DUE_AFTER_MIN, 360, AttendanceLegalParameters.BREAK_MIN_DAY, 30,
                AttendanceLegalParameters.BREAK_MIN_NIGHT, 45, AttendanceLegalParameters.MAX_NORMAL_HOURS_DAY, 8,
                AttendanceLegalParameters.MAX_NORMAL_HOURS_WEEK, 48, AttendanceLegalParameters.NIGHT_START, "22:00",
                AttendanceLegalParameters.NIGHT_END, "06:00",
                AttendanceLegalParameters.OT_MAX_DAY_TOTAL_HOURS, 12,
                AttendanceLegalParameters.OT_MAX_DAY_OFF_HOURS, 12,
                // a small monthly cap, so that a few requests reach it
                AttendanceLegalParameters.OT_MAX_MONTH_HOURS, 4).entrySet()) {
            TestLegalParameters.define(tenant, p.getKey(), p.getValue());
        }
        TestLegalParameters.define(tenant, AttendanceLegalParameters.OT_MAX_YEAR_HOURS, 200);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.OT_MAX_YEAR_EXTENDED_HOURS, 300);
        TestLegalParameters.define(tenant, AttendanceLegalParameters.OT_PROTECTED_RULES, Map.of("PREGNANCY", "BLOCK"));

        // Mon-Fri office 08:00-17:00, weekends rest, by rule from MON
        postJson(admin, "/shifts", """
                {"code":"OFFICE","nameVi":"Ca hành chính","startTime":"08:00","endTime":"17:00",
                 "breaks":[{"start":"12:00","end":"13:00"}],"graceInMin":5,"graceOutMin":5}""")
                .andExpect(status().isCreated());
        String days = "[" + java.util.stream.IntStream.range(0, 7).mapToObj(i -> i < 5
                ? "{\"dayIndex\":%d,\"dayKind\":\"WORK\",\"shiftCode\":\"OFFICE\"}".formatted(i)
                : "{\"dayIndex\":%d,\"dayKind\":\"REST\"}".formatted(i))
                .collect(Collectors.joining(",")) + "]";
        UUID pattern = UUID.fromString(JsonPath.read(body(postJson(admin, "/schedule-patterns", """
                {"code":"P5","nameVi":"5 ngày","cycleLengthDays":7,"anchorDate":"%s","days":%s}"""
                .formatted(MON, days)).andExpect(status().isCreated())), "$.pattern.id"));
        postJson(admin, "/schedule-rules", """
                {"code":"LE","priority":10,"legalEntityId":"%s","patternId":"%s","validFrom":"%s"}"""
                .formatted(le, pattern, MON)).andExpect(status().isCreated());

        UUID e = employee(tenant, admin, le, unit);
        UUID other = employee(tenant, admin, le, unit);
        // the employee's login: linked to the employment, so Core derives the ESS system role (scope SELF)
        TestUser ess = FIX.user(tenant, "emp-" + suffix + "@test.local");
        ADMIN.update("update core.user_account set employment_id = ?, person_id = ? where id = ?", e,
                ADMIN.queryForObject("select person_id from att.ext_hr_employment where employment_id = ?",
                        UUID.class, e), ess.userId());
        return new World(tenant, le, unit, admin, manager, ess, e, other);
    }

    UUID employee(UUID tenant, TestUser admin, UUID le, TestFixtures.OrgUnit unit) {
        UUID e = Ids.newId();
        UUID person = Ids.newId();
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, date '2020-01-01', 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                tenant, e, person, le, Ids.newId());
        TenantContext ctx = new TenantContext(tenant, admin.userId(), admin.identityId().toString(), "it", "vi");
        TenantContext.runWith(ctx, () -> projection.apply(new LineVersion(Ids.newId(), Ids.newId(), e, person,
                "PRIMARY", le, unit.id(), null, null, null, null, null, "STAFF", "FULL_TIME", BigDecimal.ONE,
                LocalDate.of(2020, 1, 1), null), false));
        return e;
    }

    ResultActions postJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    static UUID task(UUID subjectId) {
        return ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subjectId);
    }

    void decide(TestUser approver, UUID subjectId, String action) throws Exception {
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task(subjectId) + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"" + action + "\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
    }

    static int notifications(World w, TestUser to, String eventCode) {
        return ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and recipient_user_id = ?
                   and event_code = ?""", Integer.class, w.tenant(), to.userId(), eventCode);
    }

    static String otStatus(UUID id) {
        return ADMIN.queryForObject("select status from att.overtime_request where id = ?", String.class, id);
    }

    String plan(World w, UUID employment, LocalDate date, String start, String end) throws Exception {
        String b = body(postJson(w.admin(), "/overtime-requests", """
                {"employmentIds":["%s"],"workDate":"%s","startTime":"%s","endTime":"%s","reason":"Đơn hàng gấp"}"""
                .formatted(employment, date, start, end)).andExpect(status().isCreated()));
        return JsonPath.read(b, "$[0].request.id");
    }

    // ============================================================================================ tests

    @Test
    void essRoleHoldsTheAttendanceSelfServiceWithScopeSelf() throws Exception {
        World w = world("att-essreq-role");
        assertThat(ADMIN.queryForList("""
                select rp.permission_code from core.role_permission rp join core.role r
                    on r.tenant_id = rp.tenant_id and r.id = rp.role_id
                 where r.tenant_id = ? and r.code = 'ESS' and r.is_system""", String.class, w.tenant()))
                .contains(AttendancePermissions.ESS_VIEW, AttendancePermissions.TIMESHEET_CORRECTION_REQUEST,
                        AttendancePermissions.OVERTIME_REQUEST, AttendancePermissions.OVERTIME_CONSENT)
                .doesNotContain(AttendancePermissions.OVERTIME_CAP_OVERRIDE, AttendancePermissions.TIMESHEET_UPDATE,
                        AttendancePermissions.OVERTIME_VIEW, AttendancePermissions.TIMESHEET_VIEW);
        mvc.perform(get(BASE + "/me/employments").with(as(w.ess()))).andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].employmentId").value(w.e().toString()));
        // another employee's employment is not mine
        postJson(w.ess(), "/me/timesheet-corrections", """
                {"employmentId":"%s","workDate":"%s","correctionType":"MISSING_PUNCH","requestedOut":"%s",
                 "reasonText":"x"}""".formatted(w.other(), MON, MON.atTime(17, 0).atZone(VN).toInstant()))
                .andExpect(status().isNotFound());
        postJson(w.ess(), "/employments/" + w.other() + "/timesheet-corrections", """
                {"workDate":"%s","correctionType":"MISSING_PUNCH","requestedOut":"%s","reasonText":"x"}"""
                .formatted(MON, MON.atTime(17, 0).atZone(VN).toInstant())).andExpect(status().isForbidden());
    }

    @Test
    void employeeRequestsACorrectionOfTheirDayWithAnAttachment() throws Exception {
        World w = world("att-essreq-corr");
        LocalDateTime in = MON.atTime(7, 55);
        ADMIN.update("""
                insert into att.raw_punch (tenant_id, work_date_hint, punch_at, local_ts, tz_name, source,
                       terminal_code, enrol_id, direction, dedup_key, import_job_id, employment_id, legal_entity_id,
                       validation_status)
                values (?, ?, ?, ?, 'Asia/Ho_Chi_Minh', 'IMPORT', 'T01', '101', 'IN', ?, ?, ?, ?, 'VALID')""",
                w.tenant(), MON, java.sql.Timestamp.from(in.atZone(VN).toInstant()), in,
                UUID.randomUUID().toString(), Ids.newId(), w.e(), w.le());
        postJson(w.admin(), "/timesheets/recompute", """
                {"employmentIds":["%s"],"from":"%s","to":"%s"}""".formatted(w.e(), MON, MON))
                .andExpect(status().isOk());

        // a reason is required
        postJson(w.ess(), "/me/timesheet-corrections", """
                {"workDate":"%s","correctionType":"MISSING_PUNCH","requestedOut":"%s"}"""
                .formatted(MON, MON.atTime(17, 0).atZone(VN).toInstant()))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("reason-required"));

        // the codes the employee may ask for: work, trip, WFH, never a leave code
        mvc.perform(get(BASE + "/me/requestable-codes?lang=en").with(as(w.ess()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].code", hasItem("CT"))).andExpect(jsonPath("$[*].code", hasItem("WFH")))
                .andExpect(jsonPath("$[*].code", not(hasItem("P"))));

        // the proof is uploaded first as correction evidence of the employee's own employment (Core document)
        UUID evidence = UUID.fromString(JsonPath.read(body(mvc.perform(multipart("/api/v1/core/documents")
                        .file(new MockMultipartFile("file", "xac-nhan-kh.pdf", "application/pdf", PDF))
                        .param("documentTypeCode", "ATT_CORRECTION_EVIDENCE").param("ownerEntityId", w.e().toString())
                        .with(as(w.ess())))
                .andExpect(status().isCreated())), "$.id"));
        // nobody cites a file that is not correction evidence of the same employee
        postJson(w.ess(), "/me/timesheet-corrections", """
                {"workDate":"%s","correctionType":"MISSING_PUNCH","requestedOut":"%s","reasonText":"Quên chấm ra",
                 "attachmentDocumentIds":["%s"]}""".formatted(MON, MON.atTime(17, 0).atZone(VN).toInstant(),
                Ids.newId())).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-attachment"));
        String created = body(postJson(w.ess(), "/me/timesheet-corrections", """
                {"workDate":"%s","correctionType":"MISSING_PUNCH","requestedOut":"%s","reasonText":"Quên chấm ra",
                 "attachmentDocumentIds":["%s"]}""".formatted(MON, MON.atTime(17, 0).atZone(VN).toInstant(), evidence))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.source").value("ESS"))
                .andExpect(jsonPath("$.attachmentDocumentIds[0]").value(evidence.toString())));
        UUID correction = UUID.fromString(JsonPath.read(created, "$.id"));
        // kept on the correction: HR / payroll (att.timesheet.view) see and open it; the download is audited
        assertThat(ADMIN.queryForObject("select attachment_document_ids[1] from att.timesheet_correction where id = ?",
                UUID.class, correction)).isEqualTo(evidence);
        mvc.perform(get(BASE + "/timesheet-corrections/" + correction + "/attachments").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].fileName").value("xac-nhan-kh.pdf"));
        scans.report(w.tenant(), ADMIN.queryForObject("select object_key from core.document_version"
                + " where tenant_id = ? and document_id = ?", String.class, w.tenant(), evidence), "CLEAN");
        mvc.perform(post(BASE + "/timesheet-corrections/" + correction + "/attachments/" + evidence
                + "/download-link").with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.fileName").value("xac-nhan-kh.pdf"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'DOWNLOAD_ATTACHMENT'
                   and object_id = ?""", Integer.class, w.tenant(), correction)).isEqualTo(1);
        // CORE-P2C-01: the line manager reads the timesheets of the managed unit (att.timesheet.view through the
        // derived LINE_MANAGER role), so they see and open the evidence of a correction of their unit
        mvc.perform(get(BASE + "/timesheet-corrections/" + correction + "/attachments").with(as(w.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].fileName").value("xac-nhan-kh.pdf"));
        mvc.perform(post(BASE + "/timesheet-corrections/" + correction + "/attachments/" + evidence
                + "/download-link").with(as(w.manager()))).andExpect(status().isOk());
        // another employee of the tenant (no role, not the manager of the unit): neither the list nor the file
        TestUser nobody = FIX.user(w.tenant(), "x-" + w.tenant().toString().substring(24) + "@test.local");
        mvc.perform(get(BASE + "/timesheet-corrections/" + correction + "/attachments").with(as(nobody)))
                .andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/timesheet-corrections/" + correction + "/attachments/" + evidence
                + "/download-link").with(as(nobody))).andExpect(status().isForbidden());
        UUID instance = UUID.fromString(JsonPath.read(created, "$.workflowInstanceId"));

        // the employee (requester) attaches the proof to the request and cites it; the approver sees it
        String doc = body(mvc.perform(multipart("/api/v1/core/workflow/instances/" + instance + "/attachments")
                .file(new MockMultipartFile("file", "xac-nhan.pdf", "application/pdf", PDF)).with(as(w.ess())))
                .andExpect(status().isCreated()));
        String docId = JsonPath.read(doc, "$.id");
        mvc.perform(post("/api/v1/core/workflow/instances/" + instance + "/actions").with(as(w.ess()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"COMMENT\",\"comment\":\"Giấy xác nhận\",\"attachmentIds\":[\""
                                + docId + "\"]}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/core/workflow/instances/" + instance + "/attachments").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(docId));
        // nobody else can add a file to it
        mvc.perform(multipart("/api/v1/core/workflow/instances/" + instance + "/attachments")
                .file(new MockMultipartFile("file", "x.pdf", "application/pdf", PDF)).with(as(w.manager())))
                .andExpect(status().isNotFound());

        // the request shows in "my requests" and the T&A admin approves it: the day is recomputed
        mvc.perform(get(BASE + "/me/requests?from=" + MON + "&to=" + MON).with(as(w.ess())))
                .andExpect(jsonPath("$[0].kind").value("CORRECTION")).andExpect(jsonPath("$[0].status").value("PENDING"));
        decide(w.admin(), correction, "APPROVE");
        assertThat(ADMIN.queryForObject("select status from att.timesheet_correction where id = ?", String.class,
                correction)).isEqualTo("APPLIED");
        assertThat(ADMIN.queryForObject("""
                select day_status from att.daily_timesheet where tenant_id = ? and employment_id = ?
                   and work_date = ?""", String.class, w.tenant(), w.e(), MON)).isEqualTo("PRESENT");
    }

    @Test
    void employeeRegistersOvertimeUnderTheSameCapsAsHr() throws Exception {
        World w = world("att-essreq-ot");
        String created = body(postJson(w.ess(), "/me/overtime-requests", """
                {"workDate":"%s","startTime":"17:30","endTime":"20:30","reason":"Chạy hàng"}""".formatted(FUT))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.submitted").value(true))
                .andExpect(jsonPath("$.request.status").value("PENDING"))
                .andExpect(jsonPath("$.request.employeeConsent").value(true))
                .andExpect(jsonPath("$.request.consentMethod").value("ESS")));
        UUID first = UUID.fromString(JsonPath.read(created, "$.request.id"));
        assertThat(ADMIN.queryForObject("select count(*) from core.workflow_instance where subject_id = ?",
                Integer.class, first)).isEqualTo(1);

        // 3 h + 2 h exceed the monthly cap of 4 h: refused, nothing is kept, and the employee cannot override it
        postJson(w.ess(), "/me/overtime-requests", """
                {"workDate":"%s","startTime":"17:30","endTime":"19:30"}""".formatted(FUT.plusDays(1)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("ot-cap-month-exceeded"));
        assertThat(ADMIN.queryForObject("select count(*) from att.overtime_request where employment_id = ?",
                Integer.class, w.e())).isEqualTo(1);
        // the HR path gives the same finding, and only HR may override it with a reason
        mvc.perform(post(BASE + "/overtime-requests").with(as(w.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"employmentIds":["%s"],"workDate":"%s","startTime":"17:30","endTime":"19:30",
                                 "consent":true,"consentMethod":"PAPER","submit":true}""".formatted(w.e(),
                                FUT.plusDays(1))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$[0].submitted").value(false))
                .andExpect(jsonPath("$[0].findings[?(@.code == 'ot-cap-month-exceeded')].severity").value("BLOCK"));

        // overlapping the shift is refused as for HR; overtime is never registered for someone else
        postJson(w.ess(), "/me/overtime-requests", """
                {"workDate":"%s","startTime":"16:00","endTime":"18:00"}""".formatted(FUT.plusDays(2)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("ot-overlaps-shift"));
        postJson(w.ess(), "/me/overtime-requests", """
                {"employmentId":"%s","workDate":"%s","startTime":"17:30","endTime":"18:00"}"""
                .formatted(w.other(), FUT.plusDays(2))).andExpect(status().isNotFound());

        // the line manager approves the self-registered request
        decide(w.manager(), first, "APPROVE");
        assertThat(otStatus(first)).isEqualTo("APPROVED");
        mvc.perform(get(BASE + "/me/overtime-caps?date=" + FUT).with(as(w.ess())))
                .andExpect(jsonPath("$[0].approvedMin").value(180));
    }

    @Test
    void employeeConsentsToOrDeclinesOvertimeTheManagerPlanned() throws Exception {
        World w = world("att-essreq-consent");
        UUID planned = UUID.fromString(plan(w, w.e(), FUT, "17:30", "20:30"));
        assertThat(otStatus(planned)).isEqualTo("DRAFT");
        assertThat(notifications(w, w.ess(), "att.OvertimeConsentRequested")).isEqualTo(1);

        mvc.perform(get(BASE + "/me/overtime-requests?from=" + FUT + "&to=" + FUT.plusDays(6)).with(as(w.ess())))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].status").value("DRAFT"))
                .andExpect(jsonPath("$[0].employeeConsent").value(false));

        // consent: recorded as the employee's own (ESS) and submitted to the line manager
        postJson(w.ess(), "/me/overtime-requests/" + planned + "/consent", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.submitted").value(true))
                .andExpect(jsonPath("$.request.status").value("PENDING"))
                .andExpect(jsonPath("$.request.consentMethod").value("ESS"));
        assertThat(ADMIN.queryForObject("select updated_by from att.overtime_request where id = ?", UUID.class,
                planned)).isEqualTo(w.ess().userId());
        decide(w.manager(), planned, "APPROVE");
        assertThat(otStatus(planned)).isEqualTo("APPROVED");

        // consent to a request that the cap blocks: the consent stays, the request stays DRAFT for the manager
        UUID over = UUID.fromString(plan(w, w.e(), FUT.plusDays(1), "17:30", "19:30"));
        postJson(w.ess(), "/me/overtime-requests/" + over + "/consent", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.submitted").value(false))
                .andExpect(jsonPath("$.request.status").value("DRAFT"))
                .andExpect(jsonPath("$.request.employeeConsent").value(true))
                .andExpect(jsonPath("$.findings[?(@.code == 'ot-cap-month-exceeded')]").exists());
        // ... which HR may submit with an authorised override, as before
        postJson(w.admin(), "/overtime-requests/" + over + "/submit", "{\"capOverrideReason\":\"Mùa cao điểm\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.submitted").value(true));

        // decline: the draft is cancelled with the reason in the audit trail; a second decline is refused
        UUID declined = UUID.fromString(plan(w, w.e(), FUT.plusDays(2), "17:30", "18:30"));
        postJson(w.ess(), "/me/overtime-requests/" + declined + "/decline", "{\"reason\":\"Việc gia đình\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        postJson(w.ess(), "/me/overtime-requests/" + declined + "/decline", "{}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("overtime-request-not-awaiting-consent"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'DECLINE'
                   and object_id = ?""", Integer.class, w.tenant(), declined)).isEqualTo(1);
        // the user who planned it is told (in-app + e-mail), with a link to the request; the employee is not
        assertThat(notifications(w, w.admin(), "att.OvertimeConsentDeclined")).isEqualTo(1);
        assertThat(notifications(w, w.ess(), "att.OvertimeConsentDeclined")).isZero();
        assertThat(ADMIN.queryForObject("""
                select deep_link from core.notification where tenant_id = ? and recipient_user_id = ?
                   and event_code = 'att.OvertimeConsentDeclined' limit 1""", String.class, w.tenant(),
                w.admin().userId())).isEqualTo("/attendance/overtime-requests/" + declined);

        // somebody else's overtime: neither consent nor decline
        UUID others = UUID.fromString(plan(w, w.other(), FUT.plusDays(3), "17:30", "18:30"));
        postJson(w.ess(), "/me/overtime-requests/" + others + "/consent", "").andExpect(status().isForbidden());
        postJson(w.ess(), "/me/overtime-requests/" + others + "/decline", "{}").andExpect(status().isForbidden());
        // and HR cannot decline in the employee's name
        UUID hr = UUID.fromString(plan(w, w.e(), FUT.plusDays(4), "17:30", "18:30"));
        postJson(w.admin(), "/me/overtime-requests/" + hr + "/decline", "{}").andExpect(status().isForbidden());
    }
}
