package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.support.PeopleFixtures.Employee;

/**
 * BR-ATT-069: the team calendar shows approved and pending absences of the employments in scope and flags the working
 * days on which an org unit falls under its minimum staffing (WFH is not away, a trip is); the leave type is shown
 * only to who may view the leave; the employee sees the own team with colleagues "away".
 */
class TeamCalendarIT extends TaPhase2Dev4Base {

    @Override
    List<String> extraAdminPermissions() {
        return List.of(AttendancePermissions.TRIP_VIEW, AttendancePermissions.TRIP_REQUEST,
                AttendancePermissions.TEAM_CALENDAR_VIEW, AttendancePermissions.TEAM_CALENDAR_CONFIG);
    }

    @Override
    List<String> extraManagerPermissions() {
        return List.of(AttendancePermissions.TEAM_CALENDAR_VIEW);
    }

    @Test
    void theCalendarFlagsDaysUnderTheMinimumStaffing() throws Exception {
        World w = world("att-p2-team-cal");
        Employee c = colleague(w, "Minh");
        postJson(w.admin(), "/team-min-staffing", """
                {"legalEntityId":"%s","orgUnitId":"%s","minAvailable":2,"validFrom":"%s"}"""
                .formatted(w.le(), w.unit().id(), P1_START.minusMonths(1))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.minAvailable").value(2));
        postJson(w.admin(), "/team-min-staffing", """
                {"legalEntityId":"%s","orgUnitId":"%s","minAvailable":-1,"validFrom":"%s"}"""
                .formatted(w.le(), w.unit().id(), P1_START)).andExpect(status().isUnprocessableEntity());

        // Monday: colleague on approved leave; Tuesday: employee pending; Wednesday: employee on a trip;
        // Thursday: colleague works from home
        UUID cLeave = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/employments/" + c.employmentId()
                + "/leave-requests", """
                {"leaveTypeCode":"UNPAID_AGREED","startDate":"%s"}""".formatted(MON))
                .andExpect(status().isCreated())), "$.id"));
        approve(w, cLeave);
        leave(w, w.ess(), """
                {"leaveTypeCode":"UNPAID_AGREED","startDate":"%s"}""".formatted(MON.plusDays(1)));
        UUID trip = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/employments/" + w.e()
                + "/trip-requests", """
                {"kind":"TRIP","startDate":"%s","destination":"Hà Nội"}""".formatted(MON.plusDays(2)))
                .andExpect(status().isCreated())), "$.id"));
        approve(w, trip);
        UUID wfh = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/employments/" + c.employmentId()
                + "/trip-requests", """
                {"kind":"WFH","startDate":"%s"}""".formatted(MON.plusDays(3)))
                .andExpect(status().isCreated())), "$.id"));
        approve(w, wfh);

        String cal = body(mvc.perform(get(BASE + "/team-calendar").param("from", MON.toString())
                .param("to", MON.plusDays(6).toString()).with(as(w.admin()))).andExpect(status().isOk()));
        assertThat((List<?>) JsonPath.read(cal, "$.members")).hasSize(2);
        assertThat((List<?>) JsonPath.read(cal, "$.absences")).hasSize(4);
        // weekend is not a working day
        assertThat((List<?>) JsonPath.read(cal, "$.staffing")).hasSize(5);
        Map<String, Object> mon = day(cal, MON);
        assertThat(mon.get("scheduled")).isEqualTo(2);
        assertThat(((Number) mon.get("available")).doubleValue()).isEqualTo(1.0);
        assertThat(mon.get("underMinimum")).isEqualTo(true);
        Map<String, Object> tue = day(cal, MON.plusDays(1));
        assertThat(tue.get("underMinimum")).isEqualTo(false);
        assertThat(tue.get("underMinimumIfPendingApproved")).isEqualTo(true);
        assertThat(day(cal, MON.plusDays(2)).get("underMinimum")).isEqualTo(true);
        assertThat(day(cal, MON.plusDays(3)).get("underMinimum")).isEqualTo(false);
        assertThat(day(cal, MON.plusDays(4)).get("underMinimum")).isEqualTo(false);
        // HR may view the leave requests: the type is shown
        List<String> types = JsonPath.read(cal, "$.absences[?(@.kind == 'LEAVE')].typeCode");
        assertThat(types).containsOnly("UNPAID_AGREED");

        // the manager of the unit sees the whole team and, with the leave view, the type too
        String mgr = body(mvc.perform(get(BASE + "/team-calendar").param("from", MON.toString())
                .param("to", MON.plusDays(6).toString()).with(as(w.manager()))).andExpect(status().isOk()));
        assertThat((List<?>) JsonPath.read(mgr, "$.members")).hasSize(2);
        assertThat((List<String>) JsonPath.read(mgr, "$.absences[?(@.kind == 'LEAVE')].typeCode"))
                .containsOnly("UNPAID_AGREED");

        // ESS: colleagues are "away", WFH not shown, own leave keeps its type
        String mine = body(mvc.perform(get(BASE + "/me/team-calendar").param("from", MON.toString())
                .param("to", MON.plusDays(6).toString()).with(as(w.ess()))).andExpect(status().isOk()));
        List<String> kinds = JsonPath.read(mine, "$.absences[*].kind");
        assertThat(kinds).containsExactlyInAnyOrder("AWAY", "LEAVE", "TRIP");
        assertThat((List<?>) JsonPath.read(mine, "$.absences[?(@.kind == 'AWAY')].typeCode"))
                .containsOnlyNulls();

        // range and permission guards
        mvc.perform(get(BASE + "/team-calendar").param("from", MON.toString())
                .param("to", MON.plusDays(90).toString()).with(as(w.admin())))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get(BASE + "/team-calendar").param("from", MON.toString()).param("to", MON.toString())
                .with(as(w.ess()))).andExpect(status().isForbidden());
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> day(String json, java.time.LocalDate d) {
        List<Map<String, Object>> rows = JsonPath.read(json, "$.staffing[?(@.date == '" + d + "')]");
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }
}
