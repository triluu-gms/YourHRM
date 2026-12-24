package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.capture.CaptureCatalogues;
import vn.yourhrm.attendance.internal.domain.timesheet.DayCalculator;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Dev2 ta-p2-r2, D-ta-int-04: the legal-entity option "WFH requires a web / mobile check-in" (default off). Off, an
 * approved WFH day is worked without punches (BR-ATT-070 as built); on, a WFH day without a VALID MOBILE / WEB punch
 * is a blocking exception that shows on the exception list and the close checklist; a check-in clears it.
 */
class WfhCheckInIT extends TaPhase2Dev4Base {

    @Override
    List<String> extraAdminPermissions() {
        return List.of(AttendancePermissions.TRIP_VIEW, AttendancePermissions.TRIP_REQUEST,
                AttendancePermissions.TRIP_MANAGE);
    }

    UUID wfh(World w, LocalDate d) throws Exception {
        UUID id = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/employments/" + w.e() + "/trip-requests",
                "{\"kind\":\"WFH\",\"startDate\":\"%s\",\"reason\":\"Làm tại nhà\"}".formatted(d))
                .andExpect(status().isCreated())), "$.id"));
        approve(w, id);
        return id;
    }

    void onlinePunch(World w, LocalDate d, String hhmm, String source) {
        LocalDateTime local = LocalDateTime.of(d, LocalTime.parse(hhmm));
        ADMIN.update("""
                insert into att.raw_punch (tenant_id, work_date_hint, punch_at, local_ts, tz_name, source,
                       terminal_code, enrol_id, direction, dedup_key, capture_id, employment_id, legal_entity_id,
                       validation_status)
                values (?, ?, ?, ?, 'Asia/Ho_Chi_Minh', ?, ?, ?, 'IN', ?, ?, ?, ?, 'VALID')""",
                w.tenant(), d, java.sql.Timestamp.from(local.atZone(VN).toInstant()), local, source, source,
                "EMP:" + w.e(), UUID.randomUUID().toString(), Ids.newId(), w.e(), w.le());
    }

    String[] exceptions(World w, LocalDate d) {
        return ADMIN.queryForObject("select exceptions::text from att.daily_timesheet where employment_id = ? "
                + "and work_date = ?", String.class, w.e(), d).replaceAll("[{}]", "").split(",");
    }

    boolean blocking(World w, LocalDate d) {
        return ADMIN.queryForObject("select has_blocking_exception from att.daily_timesheet where employment_id = ? "
                + "and work_date = ?", Boolean.class, w.e(), d);
    }

    BigDecimal dayValue(World w, LocalDate d) {
        return ADMIN.queryForObject("select day_value from att.daily_timesheet where employment_id = ? "
                + "and work_date = ?", BigDecimal.class, w.e(), d);
    }

    @Test
    void wfhDaysNeedAWebOrMobileCheckInOnlyWhenTheLegalEntityTurnsTheOptionOn() throws Exception {
        World w = world("att-r2-wfh-checkin");
        calendar(w);
        LocalDate tue = MON.plusDays(1);
        wfh(w, MON);
        wfh(w, tue);
        recompute(w, w.e(), MON, tue);
        // option off (default): worked without punches
        assertThat(exceptions(w, MON)).doesNotContain(DayCalculator.WFH_MISSING_CHECKIN);
        assertThat(dayValue(w, MON)).isEqualByComparingTo("1");

        mvc.perform(put("/api/v1/core/settings/" + CaptureCatalogues.WFH_CHECKIN_REQUIRED).with(as(w.admin()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"level\":\"LEGAL_ENTITY\",\"legalEntityId\":\"%s\",\"value\":true,\"validFrom\":\"2020-01-01\"}"
                        .formatted(w.le())))
                .andExpect(status().isOk());
        // Tuesday has a web check-in, Monday nothing; a device punch would not count (WFH is at home)
        onlinePunch(w, tue, "08:05", "WEB");
        recompute(w, w.e(), MON, tue);

        assertThat(exceptions(w, MON)).contains(DayCalculator.WFH_MISSING_CHECKIN);
        assertThat(blocking(w, MON)).isTrue();
        assertThat(dayValue(w, MON)).isEqualByComparingTo("1"); // the approved WFH stays, HR resolves the exception
        assertThat(exceptions(w, tue)).doesNotContain(DayCalculator.WFH_MISSING_CHECKIN);

        // the close checklist lists it as a blocking, waivable item
        UUID p1 = period(w, P1_START);
        String checklist = body(mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/checklist").with(as(w.admin())))
                .andExpect(status().isOk()));
        List<Integer> counts = JsonPath.read(checklist, "$.items[?(@.code == 'WFH_MISSING_CHECKIN')].count");
        assertThat(counts).containsExactly(1);
        List<Boolean> waivable = JsonPath.read(checklist, "$.items[?(@.code == 'WFH_MISSING_CHECKIN')].waivable");
        assertThat(waivable).containsExactly(true);

        // a mobile check-in on Monday clears it
        onlinePunch(w, MON, "08:10", "MOBILE");
        recompute(w, w.e(), MON, MON);
        assertThat(exceptions(w, MON)).doesNotContain(DayCalculator.WFH_MISSING_CHECKIN);
    }
}
