package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.api.AttendancePermissions;

/**
 * BR-ATT-070: business trips and work from home are their own requests approved through Core's workflow; an approved
 * day counts as worked without punches (CT / CTNN / WFH), overlaps with leave are refused both ways, a pending one is
 * withdrawn, an approved one cancelled with a reason (employee before the start, HR any time), and an approved or
 * cancelled trip publishes {@code att.BusinessTripApproved}.
 */
class TripIT extends TaPhase2Dev4Base {

    @Override
    List<String> extraAdminPermissions() {
        return List.of(AttendancePermissions.TRIP_VIEW, AttendancePermissions.TRIP_REQUEST,
                AttendancePermissions.TRIP_MANAGE);
    }

    @Override
    List<String> extraEssPermissions() {
        return List.of(AttendancePermissions.TRIP_VIEW, AttendancePermissions.TRIP_REQUEST);
    }

    UUID request(World w, vn.yourhrm.support.TestFixtures.TestUser who, String json) throws Exception {
        return UUID.fromString(JsonPath.read(body(postJson(who, "/employments/" + w.e() + "/trip-requests", json)
                .andExpect(status().isCreated())), "$.id"));
    }

    @Test
    void anApprovedTripCountsAsWorkedAndIsPublished() throws Exception {
        World w = world("att-p2-trip-worked");
        // validation
        postJson(w.admin(), "/employments/" + w.e() + "/trip-requests", """
                {"kind":"TRIP","startDate":"%s"}""".formatted(MON))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("destination-required"));
        postJson(w.admin(), "/employments/" + w.e() + "/trip-requests", """
                {"kind":"TRIP","startDate":"%s","destination":"Singapore","overseas":true}""".formatted(MON))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("country-required"));
        postJson(w.admin(), "/employments/" + w.e() + "/trip-requests", """
                {"kind":"TRIP","startDate":"%s","destination":"Đà Nẵng"}""".formatted(MON.plusDays(5)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("no-working-days"));

        // Monday - Tuesday noon in Da Nang, Wednesday overseas
        UUID trip = request(w, w.admin(), """
                {"kind":"TRIP","startDate":"%s","endDate":"%s","endPart":"AM","destination":"Đà Nẵng",
                 "purpose":"Khảo sát","projectCode":"PRJ-1"}""".formatted(MON, MON.plusDays(1)));
        assertThat(ADMIN.queryForObject("select status from att.business_trip where id = ?", String.class, trip))
                .isEqualTo("PENDING");
        assertThat(ADMIN.queryForObject("select duration_days from att.business_trip where id = ?",
                BigDecimal.class, trip)).isEqualByComparingTo("1.5");
        // the same half days again are refused, a leave over them too
        postJson(w.admin(), "/employments/" + w.e() + "/trip-requests", """
                {"kind":"WFH","startDate":"%s"}""".formatted(MON.plusDays(1)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("trip-overlap"));
        postJson(w.admin(), "/employments/" + w.e() + "/leave-requests", """
                {"leaveTypeCode":"UNPAID_AGREED","startDate":"%s"}""".formatted(MON))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("trip-overlap"));
        approve(w, trip);
        assertThat(ADMIN.queryForObject("select status from att.business_trip where id = ?", String.class, trip))
                .isEqualTo("APPROVED");

        UUID abroad = request(w, w.admin(), """
                {"kind":"TRIP","startDate":"%s","destination":"Singapore","overseas":true,"countryCode":"sg"}"""
                .formatted(MON.plusDays(2)));
        approve(w, abroad);
        // a WFH on Tuesday afternoon, the free half day
        UUID wfh = request(w, w.admin(), """
                {"kind":"WFH","startDate":"%s","startPart":"PM","reason":"Chờ sửa nhà"}""".formatted(MON.plusDays(1)));
        approve(w, wfh);
        recompute(w, w.e(), MON, MON.plusDays(4));

        assertThat(day(w, MON, "day_status")).isEqualTo("PRESENT");
        assertThat(day(w, MON, "primary_code")).isEqualTo("CT");
        assertThat(dayValue(w, MON)).isEqualByComparingTo("1");
        assertThat(day(w, MON.plusDays(1), "day_status")).isEqualTo("PRESENT");
        assertThat(dayValue(w, MON.plusDays(1))).isEqualByComparingTo("1");
        assertThat(day(w, MON.plusDays(2), "primary_code")).isEqualTo("CTNN");
        // Thursday: no trip, no punches
        assertThat(day(w, MON.plusDays(3), "day_status")).isNotEqualTo("PRESENT");

        // HR cancels the overseas trip with a reason: the day loses its code, the cancellation is published
        postJson(w.admin(), "/trip-requests/" + abroad + "/cancel", "{}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("reason-required"));
        postJson(w.admin(), "/trip-requests/" + abroad + "/cancel", "{\"reason\":\"Hoãn chuyến\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelReason").value("Hoãn chuyến"));
        assertThat(day(w, MON.plusDays(2), "primary_code")).isNotEqualTo("CTNN");

        assertThat(ADMIN.queryForList("""
                select (payload ->> 'tripId') || ':' || (payload ->> 'status') from att.outbox_event
                 where tenant_id = ? and event_type = 'att.BusinessTripApproved' order by created_at, id""",
                String.class, w.tenant())).containsExactly(trip + ":APPROVED", abroad + ":APPROVED",
                abroad + ":CANCELLED");
        assertThat(ADMIN.queryForObject("""
                select payload ->> 'countryCode' from att.outbox_event where tenant_id = ?
                   and event_type = 'att.BusinessTripApproved' and payload ->> 'tripId' = ? limit 1""", String.class,
                w.tenant(), abroad.toString())).isEqualTo("SG");
        // WFH publishes nothing for People
        mvc.perform(get(BASE + "/trip-requests").param("from", MON.toString()).param("to", MON.plusDays(6).toString())
                        .with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void theEmployeeFilesWithdrawsAndCancelsBeforeTheStart() throws Exception {
        World w = world("att-p2-trip-ess");
        UUID pending = request(w, w.ess(), """
                {"kind":"WFH","startDate":"%s","endDate":"%s"}""".formatted(NEXT_MON, NEXT_MON.plusDays(1)));
        // a leave on those days is refused, the trip side refuses a leave-covered day
        postJson(w.ess(), "/employments/" + w.e() + "/leave-requests", """
                {"leaveTypeCode":"UNPAID_AGREED","startDate":"%s"}""".formatted(NEXT_MON))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("trip-overlap"));
        postJson(w.ess(), "/trip-requests/" + pending + "/cancel", "{\"reason\":\"x\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not-approved"));
        postJson(w.ess(), "/trip-requests/" + pending + "/withdraw", "{\"reason\":\"Đổi lịch\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(ADMIN.queryForObject("""
                select status from core.workflow_instance where subject_id = ?""", String.class, pending))
                .isEqualTo("CANCELLED");

        UUID leaveId = leave(w, w.ess(), """
                {"leaveTypeCode":"UNPAID_AGREED","startDate":"%s"}""".formatted(NEXT_MON.plusDays(3)));
        assertThat(leaveId).isNotNull();
        postJson(w.ess(), "/employments/" + w.e() + "/trip-requests", """
                {"kind":"TRIP","startDate":"%s","destination":"Huế"}""".formatted(NEXT_MON.plusDays(3)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("leave-overlap"));

        UUID trip = request(w, w.ess(), """
                {"kind":"TRIP","startDate":"%s","destination":"Huế"}""".formatted(NEXT_MON.plusDays(2)));
        approve(w, trip);
        postJson(w.ess(), "/trip-requests/" + trip + "/cancel", "{\"reason\":\"Khách hủy\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));

        // the ESS "my requests" list shows the trip and the WFH
        String mine = body(mvc.perform(get(BASE + "/me/requests").param("from", NEXT_MON.toString())
                .param("to", NEXT_MON.plusDays(6).toString()).with(as(w.ess()))).andExpect(status().isOk()));
        List<String> kinds = JsonPath.read(mine, "$[*].kind");
        assertThat(kinds).contains("TRIP", "WFH", "LEAVE");
        // the manager without the trip permission sees nothing
        mvc.perform(get(BASE + "/trip-requests/" + trip).with(as(w.manager()))).andExpect(status().isForbidden());
    }

    String day(World w, LocalDate d, String column) {
        return ADMIN.queryForObject("select " + column + " from att.daily_timesheet where employment_id = ? "
                + "and work_date = ?", String.class, w.e(), d);
    }

    BigDecimal dayValue(World w, LocalDate d) {
        return ADMIN.queryForObject("select day_value from att.daily_timesheet where employment_id = ? "
                + "and work_date = ?", BigDecimal.class, w.e(), d);
    }
}
