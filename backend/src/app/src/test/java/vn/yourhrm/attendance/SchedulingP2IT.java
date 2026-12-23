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
}
