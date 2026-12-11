package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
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
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Review 2026-12-07 §3.3 gaps of T&amp;A import and holidays:
 * <ul>
 *   <li>ATT-025 / US-ATT-020 (Q13): void of a wrong punch import batch: raw punches stay, the batch's punches leave
 *       processing, the days are recomputed; reason, permission, scope, CLOSED period block, audit; re-import;</li>
 *   <li>ATT-015 / US-ATT-011: bulk schedule assignment by Excel on Core's import engine (template, dry run, error
 *       rows, effective-dated assignment with the overlap rules of the manual API, idempotent re-run, rollback);</li>
 *   <li>ATT-002: the lunar-based holidays of a year generated into a calendar as a draft, applied or discarded.</li>
 * </ul>
 */
class ImportBatchesAndLunarDraftsIT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final LocalDate TODAY = LocalDate.now(VN);
    /** The first Monday of the previous month (its partitions exist and its week is in the past). */
    static final LocalDate MON = TODAY.minusMonths(1).withDayOfMonth(1)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    static final LocalDate HIRE = LocalDate.of(2020, 1, 1);
    static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    AssignmentProjection projection;

    @Autowired
    DocumentScanResults scans;

    record World(UUID tenant, TestUser admin, UUID le, Employee emp, String employeeNo, UUID weekdays,
            UUID sixDays) {
        UUID e() {
            return emp.employmentId();
        }
    }

    World world(String slug, boolean scheduled) throws Exception {
        UUID tenant = FIX.tenant(slug);
        List<String> perms = new ArrayList<>(FIX.allCorePermissions());
        perms.addAll(PPL.allHrPermissions());
        perms.addAll(List.of(AttendancePermissions.SCHEDULE_CONFIG_VIEW, AttendancePermissions.SCHEDULE_CONFIG_UPDATE,
                AttendancePermissions.SCHEDULE_ASSIGNMENT_VIEW, AttendancePermissions.SCHEDULE_ASSIGNMENT_UPDATE,
                AttendancePermissions.SCHEDULE_ASSIGNMENT_IMPORT, AttendancePermissions.TIMESHEET_VIEW,
                AttendancePermissions.PUNCH_VIEW, AttendancePermissions.PUNCH_IMPORT, AttendancePermissions.PUNCH_VOID,
                AttendancePermissions.HOLIDAY_CALENDAR_VIEW, AttendancePermissions.HOLIDAY_CALENDAR_UPDATE));
        UUID role = FIX.role(tenant, "TA_ADMIN", false, perms.toArray(String[]::new));
        TestUser admin = FIX.user(tenant, "ta-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID le = FIX.legalEntity(tenant, "LE1");
        var unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        Employee emp = PPL.employee(tenant, le, unit, "Lê", "Minh", HIRE);
        String no = ADMIN.queryForObject("select employee_no from hr.employment where id = ?", String.class,
                emp.employmentId());
        Map<String, Object> lps = Map.of(AttendanceLegalParameters.BREAK_DUE_AFTER_MIN, 360,
                AttendanceLegalParameters.BREAK_MIN_DAY, 30, AttendanceLegalParameters.BREAK_MIN_NIGHT, 45,
                AttendanceLegalParameters.MAX_NORMAL_HOURS_DAY, 8, AttendanceLegalParameters.MAX_NORMAL_HOURS_WEEK, 48,
                AttendanceLegalParameters.NIGHT_START, "22:00", AttendanceLegalParameters.NIGHT_END, "06:00");
        lps.forEach((k, v) -> TestLegalParameters.define(tenant, k, v));
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, ?, 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                tenant, emp.employmentId(), emp.personId(), le, HIRE, Ids.newId());
        TenantContext.callWith(new TenantContext(tenant, admin.userId(), admin.identityId().toString(), "it",
                "vi-VN"), (Callable<Void>) () -> {
                    projection.apply(new LineVersion(Ids.newId(), emp.assignmentKey(), emp.employmentId(),
                            emp.personId(), "PRIMARY", le, unit.id(), null, null, null, null, null, "STAFF",
                            "FULL_TIME", BigDecimal.ONE, HIRE, null), false);
                    return null;
                });
        UUID weekdays = pattern(admin, "T2T6", 5);
        UUID sixDays = pattern(admin, "T2T7", 6);
        World w = new World(tenant, admin, le, emp, no, weekdays, sixDays);
        if (scheduled) {
            postJson(admin, "/employments/" + w.e() + "/schedule-assignments", """
                    {"assignmentKey":"%s","patternId":"%s","validFrom":"%s"}""".formatted(emp.assignmentKey(),
                    weekdays, MON.minusMonths(1))).andExpect(status().isCreated());
        }
        return w;
    }

    /** Office shift 08:00-17:00 (created once per tenant) on the first {@code workDays} days of a 7-day week. */
    UUID pattern(TestUser admin, String code, int workDays) throws Exception {
        mvc.perform(post(BASE + "/shifts").with(as(admin)).contentType(MediaType.APPLICATION_JSON).content("""
                {"code":"HC","nameVi":"Hành chính","startTime":"08:00","endTime":"17:00",
                 "breaks":[{"start":"12:00","end":"13:00"}],"graceInMin":5,"graceOutMin":5}"""));
        List<String> days = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            days.add(i < workDays ? "{\"dayIndex\":%d,\"dayKind\":\"WORK\",\"shiftCode\":\"HC\"}".formatted(i)
                    : "{\"dayIndex\":%d,\"dayKind\":\"REST\"}".formatted(i));
        }
        return UUID.fromString(JsonPath.read(body(postJson(admin, "/schedule-patterns", """
                {"code":"%s","nameVi":"Lịch %s","cycleLengthDays":7,"anchorDate":"2020-01-06","days":[%s]}"""
                .formatted(code, code, String.join(",", days))).andExpect(status().isCreated())), "$.pattern.id"));
    }

    ResultActions postJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    // ------------------------------------------------------------------------------------------ import helpers

    UUID validated(World w, String type, List<String> cols, List<List<String>> rows) throws Exception {
        byte[] content = LeaveIT.xlsx(cols, rows, List.of());
        String b = body(mvc.perform(multipart("/api/v1/core/imports/jobs").file(new MockMultipartFile("file",
                        "data.xlsx", "application/octet-stream", content)).param("importType", type)
                .param("legalEntityId", w.le().toString()).with(as(w.admin()))).andExpect(status().isAccepted()));
        UUID job = UUID.fromString(JsonPath.read(b, "$.id"));
        UUID file = UUID.fromString(JsonPath.read(b, "$.fileDocumentId"));
        String key = ADMIN.queryForObject("select object_key from core.document_version where tenant_id = ? and "
                + "document_id = ? and version_no = 1", String.class, w.tenant(), file);
        scans.report(w.tenant(), key, "CLEAN");
        await(w, job, "VALIDATED");
        return job;
    }

    String await(World w, UUID job, String expected) throws Exception {
        String last = null;
        for (int i = 0; i < 300; i++) {
            String b = body(mvc.perform(get("/api/v1/core/imports/jobs/" + job).with(as(w.admin()))));
            last = JsonPath.read(b, "$.status");
            if (expected.equals(last)) {
                return b;
            }
            if ("FAILED".equals(last)) {
                throw new AssertionError("Job failed: " + JsonPath.read(b, "$.failureReason"));
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Job " + job + " stayed " + last + ", expected " + expected);
    }

    void commit(World w, UUID job) throws Exception {
        mvc.perform(post("/api/v1/core/imports/jobs/" + job + "/commit").with(as(w.admin())))
                .andExpect(status().isAccepted());
        await(w, job, "COMMITTED");
    }

    ResultActions rows(World w, UUID job, String status) throws Exception {
        return mvc.perform(get("/api/v1/core/imports/jobs/" + job + "/rows").param("status", status)
                .with(as(w.admin())));
    }

    Map<String, Object> day(World w, LocalDate d) {
        return ADMIN.queryForMap("""
                select day_status, primary_code, worked_hours from att.daily_timesheet
                 where tenant_id = ? and employment_id = ? and work_date = ?""", w.tenant(), w.e(), d);
    }

    /** The day's status once processing caught up (the import commit triggers it after Core's worker finished). */
    String dayStatus(World w, LocalDate d, String expected) throws InterruptedException {
        String last = null;
        for (int i = 0; i < 100; i++) {
            last = (String) day(w, d).get("day_status");
            if (expected.equals(last)) {
                return last;
            }
            Thread.sleep(100);
        }
        return last;
    }

    int rawPunches(World w) {
        return ADMIN.queryForObject("select count(*) from att.raw_punch where tenant_id = ?", Integer.class,
                w.tenant());
    }

    // ---------------------------------------------------------------------------------- ATT-025 / US-ATT-020

    @Test
    void aWrongPunchBatchIsVoidedWithoutTouchingTheRawPunchesAndItsDaysAreRecomputed() throws Exception {
        World w = world("att-void", true);
        List<String> cols = List.of("employee_no", "punch_date", "punch_time", "direction");
        String no = w.employeeNo();
        LocalDate tue = MON.plusDays(1);
        List<List<String>> file = List.of(
                List.of(no, VN_DATE.format(MON), "07:55", "IN"), List.of(no, VN_DATE.format(MON), "17:05", "OUT"),
                List.of(no, VN_DATE.format(tue), "07:58", "IN"), List.of(no, VN_DATE.format(tue), "17:02", "OUT"));
        UUID job = validated(w, "ATT_PUNCH_EXCEL", cols, file);
        commit(w, job);
        assertThat(dayStatus(w, MON, "PRESENT")).isEqualTo("PRESENT");
        assertThat(rawPunches(w)).isEqualTo(4);

        // the batch list (US-ATT-020 history)
        String from = MON.minusDays(1).toString();
        String to = MON.plusDays(7).toString();
        mvc.perform(get(BASE + "/punch-imports").param("from", from).param("to", to).with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].importJobId").value(job.toString()))
                .andExpect(jsonPath("$[0].punchCount").value(4)).andExpect(jsonPath("$[0].validCount").value(4))
                .andExpect(jsonPath("$[0].employmentCount").value(1)).andExpect(jsonPath("$[0].voided").value(false));

        // a reason is required; the permission is needed
        postJson(w.admin(), "/punch-imports/" + job + "/void", "{\"reason\":\"  \"}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("reason-required"));
        UUID viewer = FIX.role(w.tenant(), "TA_VIEW", false, AttendancePermissions.PUNCH_VIEW);
        TestUser clerk = FIX.user(w.tenant(), "clerk-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(clerk, viewer, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        postJson(clerk, "/punch-imports/" + job + "/void", "{\"reason\":\"Sai tệp\"}")
                .andExpect(status().isForbidden());

        // a day of the batch in a CLOSED period blocks the void (Q13); reopened, it goes through
        UUID period = Ids.newId();
        ADMIN.update("""
                insert into att.attendance_period (tenant_id, id, legal_entity_id, pay_group_id, period_start,
                       period_end, status, current_version)
                values (?, ?, ?, ?, ?, ?, 'CLOSED', 1)""", w.tenant(), period, w.le(), Ids.newId(), tue, tue);
        postJson(w.admin(), "/punch-imports/" + job + "/void", "{\"reason\":\"Sai tệp\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("period-closed"));
        ADMIN.update("update att.attendance_period set status = 'OPEN', reopen_reason = 'test' where id = ?", period);

        postJson(w.admin(), "/punch-imports/" + job + "/void", "{\"reason\":\"Nhầm tệp của chi nhánh khác\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.batch.voided").value(true))
                .andExpect(jsonPath("$.batch.voidReason").value("Nhầm tệp của chi nhánh khác"))
                .andExpect(jsonPath("$.employmentsRecomputed").value(1))
                .andExpect(jsonPath("$.recomputeFrom").value(MON.minusDays(1).toString()));
        postJson(w.admin(), "/punch-imports/" + job + "/void", "{\"reason\":\"again\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("batch-already-voided"));

        // evidence kept, processing without the batch: the days were recomputed after commit
        assertThat(rawPunches(w)).isEqualTo(4);
        assertThat(day(w, MON)).containsEntry("day_status", "ABSENT").containsEntry("primary_code", "V");
        mvc.perform(get(BASE + "/employments/" + w.e() + "/punches").param("from", from).param("to", to)
                .with(as(w.admin()))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get(BASE + "/punch-imports/" + job).with(as(w.admin())))
                .andExpect(jsonPath("$.voided").value(true)).andExpect(jsonPath("$.punchCount").value(4));
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and action ="
                + " 'VOID' and object_type = 'punch_import_batch'", Integer.class, w.tenant())).isOne();
        assertThatThrownBy(() -> ADMIN.update("update att.punch_import_void set reason = 'x' where tenant_id = ?",
                w.tenant())).hasMessageContaining("append-only");

        // the corrected file is imported again: its punches are stored again and processed
        UUID again = validated(w, "ATT_PUNCH_EXCEL", cols, file.subList(0, 2));
        commit(w, again);
        assertThat(rawPunches(w)).isEqualTo(6);
        assertThat(ADMIN.queryForObject("select count(*) from att.raw_punch where tenant_id = ? and import_job_id = ?"
                + " and validation_status = 'VALID'", Integer.class, w.tenant(), again)).isEqualTo(2);
        assertThat(dayStatus(w, MON, "PRESENT")).isEqualTo("PRESENT");
        // ... and a third upload of the same punches stores nothing new
        UUID third = validated(w, "ATT_PUNCH_EXCEL", cols, file.subList(0, 2));
        rows(w, third, "WARNING").andExpect(jsonPath("$[*].messages[*].code", hasItem("already-imported")));
        commit(w, third);
        assertThat(rawPunches(w)).isEqualTo(6);
    }

    // ---------------------------------------------------------------------------------- ATT-015 / US-ATT-011

    @Test
    void schedulesAreAssignedInBulkFromExcelWithTheRulesOfOneAssignment() throws Exception {
        World w = world("att-sched-imp", false);
        mvc.perform(get("/api/v1/core/imports/types/ATT_SCHEDULE_ASSIGNMENT/template").param("lang", "vi")
                .with(as(w.admin()))).andExpect(status().isOk());
        List<String> cols = List.of("employee_no", "assignment_type", "pattern_code", "valid_from", "valid_to");
        String no = w.employeeNo();
        List<List<String>> file = List.of(
                List.of(no, "", "T2T6", VN_DATE.format(MON), VN_DATE.format(MON.plusDays(6))),
                List.of(no, "PRIMARY", "t2t7", VN_DATE.format(MON.plusDays(7)), ""),
                List.of(no, "", "T2T6", VN_DATE.format(MON.plusDays(3)), VN_DATE.format(MON.plusDays(9))),
                List.of(no, "", "NOPE", VN_DATE.format(MON.plusDays(30)), ""),
                List.of("NV-KHONG-CO", "", "T2T6", VN_DATE.format(MON), ""),
                List.of(no, "", "T2T6", VN_DATE.format(MON.plusDays(40)), VN_DATE.format(MON.plusDays(35))));
        UUID job = validated(w, "ATT_SCHEDULE_ASSIGNMENT", cols, file);
        mvc.perform(get("/api/v1/core/imports/jobs/" + job).with(as(w.admin())))
                .andExpect(jsonPath("$.rowCount").value(6)).andExpect(jsonPath("$.errorCount").value(4));
        rows(w, job, "ERROR")
                .andExpect(jsonPath("$[*].messages[*].code", hasItem("overlap-in-file")))
                .andExpect(jsonPath("$[*].messages[*].code", hasItem("unknown-pattern")))
                .andExpect(jsonPath("$[*].messages[*].code", hasItem("employee-not-found")))
                .andExpect(jsonPath("$[*].messages[*].code", hasItem("invalid-period")));
        assertThat(ADMIN.queryForObject("select count(*) from att.schedule_assignment where tenant_id = ?",
                Integer.class, w.tenant())).isZero(); // the dry run wrote nothing
        commit(w, job);

        List<Map<String, Object>> rows = ADMIN.queryForList("""
                select pattern_id, valid_from, valid_to, source from att.schedule_assignment
                 where tenant_id = ? and status = 'ACTIVE' order by valid_from""", w.tenant());
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst()).containsEntry("pattern_id", w.weekdays()).containsEntry("source", "IMPORT")
                .containsEntry("valid_from", java.sql.Date.valueOf(MON))
                .containsEntry("valid_to", java.sql.Date.valueOf(MON.plusDays(7))); // inclusive end → exclusive
        assertThat(rows.get(1)).containsEntry("pattern_id", w.sixDays()).containsEntry("valid_to", null);
        // the imported schedule drives processing: the Saturday of the second week is a working day
        assertThat(day(w, MON.plusDays(12))).containsEntry("day_status", "ABSENT");

        // the same row again is skipped; an overlap with an imported schedule is refused like the manual API
        UUID again = validated(w, "ATT_SCHEDULE_ASSIGNMENT", cols, List.of(file.getFirst(),
                List.of(no, "", "T2T6", VN_DATE.format(MON.plusDays(20)), "")));
        rows(w, again, "WARNING").andExpect(jsonPath("$[0].messages[0].code").value("already-assigned"));
        rows(w, again, "ERROR").andExpect(jsonPath("$[0].messages[0].code").value("schedule-assignment-overlap"));
        postJson(w.admin(), "/employments/" + w.e() + "/schedule-assignments", """
                {"assignmentKey":"%s","patternId":"%s","validFrom":"%s"}""".formatted(w.emp().assignmentKey(),
                w.weekdays(), MON.plusDays(2))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("schedule-assignment-overlap"));

        // rollback within Core's window cancels the imported schedules
        mvc.perform(post("/api/v1/core/imports/jobs/" + job + "/rollback").with(as(w.admin())))
                .andExpect(status().is2xxSuccessful());
        await(w, job, "ROLLED_BACK");
        assertThat(ADMIN.queryForObject("select count(*) from att.schedule_assignment where tenant_id = ? and"
                + " status = 'ACTIVE'", Integer.class, w.tenant())).isZero();
    }

    // ------------------------------------------------------------------------------------------------ ATT-002

    @Test
    void lunarHolidaysAreGeneratedAsADraftAndOnlyAppliedOnReview() throws Exception {
        World w = world("att-lunar", false);
        UUID cal = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/holiday-calendars", """
                {"code":"VN-LUNAR","nameVi":"Lịch ngày lễ"}""").andExpect(status().isCreated())), "$.id"));
        String base = "/holiday-calendars/" + cal + "/lunar-drafts";
        String draft = body(postJson(w.admin(), base, "{\"year\":2026}").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT")).andExpect(jsonPath("$.tzOffsetHours").value(7))
                .andExpect(jsonPath("$.lines", hasSize(6)))
                .andExpect(jsonPath("$.lines[1].holidayDate").value("2026-02-17"))
                .andExpect(jsonPath("$.lines[1].lunarMonth").value(1))
                .andExpect(jsonPath("$.lines[5].holidayDate").value("2026-04-26"))
                .andExpect(jsonPath("$.lines[5].holidayCode").value("HUNG_KINGS")));
        UUID draftId = UUID.fromString(JsonPath.read(draft, "$.id"));
        // the draft writes no holiday date; a second open draft of the year is refused
        assertThat(ADMIN.queryForObject("select count(*) from att.holiday_date where tenant_id = ?", Integer.class,
                w.tenant())).isZero();
        postJson(w.admin(), base, "{\"year\":2026}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("holiday-draft-exists"));
        postJson(w.admin(), base, "{\"year\":2027,\"tetDaysBefore\":5}")
                .andExpect(status().isUnprocessableContent());

        // a date the calendar already has is flagged and skipped on apply
        postJson(w.admin(), "/holiday-calendars/" + cal + "/dates", """
                {"holidayDate":"2026-02-17","dayType":"PUBLIC","holidayCode":"TET_AL","nameVi":"Mùng 1 Tết"}""")
                .andExpect(status().isCreated());
        mvc.perform(get(BASE + base + "/" + draftId).with(as(w.admin())))
                .andExpect(jsonPath("$.lines[1].existing").value(true))
                .andExpect(jsonPath("$.lines[0].existing").value(false));
        postJson(w.admin(), base + "/" + draftId + "/apply", "{\"version\":0,\"note\":\"Theo thông báo nghỉ Tết\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.added", hasSize(5)))
                .andExpect(jsonPath("$.skipped[0]").value("2026-02-17"))
                .andExpect(jsonPath("$.draft.status").value("APPLIED"));
        assertThat(ADMIN.queryForList("""
                select holiday_date::text from att.holiday_date where tenant_id = ? and status = 'ACTIVE'
                 order by holiday_date""", String.class, w.tenant())).containsExactly("2026-02-16", "2026-02-17",
                "2026-02-18", "2026-02-19", "2026-02-20", "2026-04-26");
        assertThat(ADMIN.queryForObject("select lunar_month || '/' || lunar_day from att.holiday_date where"
                + " tenant_id = ? and holiday_date = date '2026-04-26'", String.class, w.tenant())).isEqualTo("3/10");
        postJson(w.admin(), base + "/" + draftId + "/apply", "{\"version\":1}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("holiday-draft-decided"));

        // another year, discarded: nothing applied
        String d2027 = body(postJson(w.admin(), base, "{\"year\":2027,\"tetDaysBefore\":2}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.lines[0].holidayDate").value("2027-02-04")));
        postJson(w.admin(), base + "/" + JsonPath.read(d2027, "$.id") + "/discard", "{\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DISCARDED"));
        mvc.perform(get(BASE + base).with(as(w.admin()))).andExpect(jsonPath("$", hasSize(2)));
        assertThat(ADMIN.queryForObject("select count(*) from att.holiday_date where tenant_id = ? and"
                + " extract(year from holiday_date) = 2027", Integer.class, w.tenant())).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and"
                + " object_type = 'holiday_draft' and action in ('GENERATE', 'APPLY_LUNAR_DRAFT', 'DISCARD')",
                Integer.class, w.tenant())).isEqualTo(4);
    }
}
