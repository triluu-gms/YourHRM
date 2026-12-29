package vn.yourhrm.attendance;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.AttendanceLegalParameters;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestLegalParameters;

/**
 * BR-ATT-081: the manager dashboard shows per team member present / late / absent / on leave / on trip, the team's
 * pending requests and the overtime against the caps, in the manager's scope only.
 */
class MssDashboardIT extends TaPhase2Dev4Base {

    @Override
    List<String> extraAdminPermissions() {
        return List.of(AttendancePermissions.TRIP_VIEW, AttendancePermissions.TRIP_REQUEST,
                AttendancePermissions.MSS_VIEW);
    }

    @Override
    List<String> extraManagerPermissions() {
        return List.of(AttendancePermissions.MSS_VIEW);
    }

    @Test
    void theDashboardShowsWhoIsInLateAbsentOrAway() throws Exception {
        World w = world("att-p2-mss");
        // without the legal OT caps the dashboard still answers (no cap columns)
        mvc.perform(get(BASE + "/mss/dashboard").param("date", MON.toString()).with(as(w.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.members[0].otMonthCapMin").doesNotExist());
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.OT_MAX_DAY_TOTAL_HOURS, 12);
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.OT_MAX_DAY_OFF_HOURS, 12);
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.OT_MAX_MONTH_HOURS, 40);
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.OT_MAX_YEAR_HOURS, 200);
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.OT_MAX_YEAR_EXTENDED_HOURS, 300);
        TestLegalParameters.define(w.tenant(), AttendanceLegalParameters.OT_PROTECTED_RULES, java.util.Map.of(
                "PREGNANCY", "BLOCK", "CHILD_UNDER_12M", "CONSENT", "MINOR", "BLOCK", "DISABILITY", "CONSENT",
                "ELDERLY_WORKER", "ALLOW", "HAZARDOUS_JOB", "ALLOW"));
        Employee onTime = colleague(w, "An");
        Employee onLeave = colleague(w, "Bình");
        Employee absent = colleague(w, "Cường");
        Employee onTrip = colleague(w, "Dũng");
        punch(w, w.e(), MON, "08:30", "IN");
        punch(w, onTime.employmentId(), MON, "07:55", "IN");
        UUID l = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/employments/" + onLeave.employmentId()
                + "/leave-requests", """
                {"leaveTypeCode":"UNPAID_AGREED","startDate":"%s"}""".formatted(MON))
                .andExpect(status().isCreated())), "$.id"));
        approve(w, l);
        UUID t = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/employments/" + onTrip.employmentId()
                + "/trip-requests", """
                {"kind":"TRIP","startDate":"%s","destination":"Cần Thơ"}""".formatted(MON)).andExpect(
                status().isCreated())), "$.id"));
        approve(w, t);
        // pending: a leave of the employee next week
        leave(w, w.ess(), """
                {"leaveTypeCode":"UNPAID_AGREED","startDate":"%s"}""".formatted(NEXT_MON));

        String json = body(mvc.perform(get(BASE + "/mss/dashboard").param("date", MON.toString())
                .with(as(w.manager()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.members.length()").value(5))
                .andExpect(jsonPath("$.counts.LATE").value(1))
                .andExpect(jsonPath("$.counts.PRESENT").value(1))
                .andExpect(jsonPath("$.counts.ON_LEAVE").value(1))
                .andExpect(jsonPath("$.counts.ON_TRIP").value(1))
                .andExpect(jsonPath("$.counts.ABSENT").value(1))
                .andExpect(jsonPath("$.pendingCounts.LEAVE").value(1))
                .andExpect(jsonPath("$.pending[0].employmentId").value(w.e().toString())));
        org.assertj.core.api.Assertions.assertThat((List<String>) JsonPath.read(json,
                "$.members[?(@.employmentId == '" + w.e() + "')].firstIn")).containsExactly("08:30:00");
        org.assertj.core.api.Assertions.assertThat((List<Object>) JsonPath.read(json,
                "$.members[?(@.employmentId == '" + absent.employmentId() + "')].otMonthCapMin"))
                .containsExactly(2400);
        // the leave type is shown to the manager who may view leave requests
        org.assertj.core.api.Assertions.assertThat((List<String>) JsonPath.read(json,
                "$.members[?(@.employmentId == '" + onLeave.employmentId() + "')].leaveTypeCode"))
                .containsExactly("UNPAID_AGREED");

        mvc.perform(get(BASE + "/mss/dashboard").with(as(w.ess()))).andExpect(status().isForbidden());
    }
}
