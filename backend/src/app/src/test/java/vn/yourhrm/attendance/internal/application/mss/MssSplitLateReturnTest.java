package vn.yourhrm.attendance.internal.application.mss;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.application.mss.MssDashboardService.LateReturn;
import vn.yourhrm.attendance.internal.domain.schedule.ShiftLayout;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Punch;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Shift;

/**
 * Dev4 ta-p2-r3 (D-ta-r2-dev4-08): the MSS dashboard's late return after the gap of a SPLIT shift (BR-ATT-013), split
 * 07:00-21:00 with the gap 11:00-17:00 and a grace of 5 minutes.
 */
class MssSplitLateReturnTest {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final LocalDate D = LocalDate.of(2027, 1, 4);
    static final LocalDateTime START = D.atTime(7, 0);

    static Shift split() {
        return new Shift(UUID.randomUUID(), new ShiftLayout(LocalTime.of(7, 0), LocalTime.of(21, 0),
                List.of(new ShiftLayout.Break(LocalTime.of(11, 0), LocalTime.of(17, 0), 360, false, false, true))), 5,
                5, null, 120, 240, null, null, new BigDecimal("8"), BigDecimal.ONE, "SPLIT", "SPLIT", null, null);
    }

    static Shift fixed() {
        return new Shift(UUID.randomUUID(), new ShiftLayout(LocalTime.of(8, 0), LocalTime.of(17, 0),
                List.of(new ShiftLayout.Break(LocalTime.of(12, 0), LocalTime.of(13, 0), 60, false, false))), 5, 5,
                null, 120, 240, null, null, new BigDecimal("8"), BigDecimal.ONE, null);
    }

    static List<Punch> punches(String... hhmmDir) {
        return Arrays.stream(hhmmDir).map(x -> {
            String[] p = x.split(" ");
            return new Punch(UUID.randomUUID(), D.atTime(LocalTime.parse(p[0])).atZone(VN).toInstant(),
                    p.length > 1 ? p[1] : "UNKNOWN", "RAW");
        }).toList();
    }

    static LateReturn check(Shift s, List<Punch> p, LocalDateTime now) {
        return MssDashboardService.splitLateReturn(s, START, p, VN, 5, now);
    }

    @Test
    void aReturnAfterTheGapBeyondTheGraceIsLate() {
        assertThat(check(split(), punches("07:00", "11:00", "17:20", "21:00"), null))
                .isEqualTo(new LateReturn(D.atTime(17, 0), D.atTime(17, 20)));
        // with directions: the last punch by 17:05 is an OUT
        assertThat(check(split(), punches("06:58 IN", "11:01 OUT", "17:30 IN"), null))
                .isEqualTo(new LateReturn(D.atTime(17, 0), D.atTime(17, 30)));
        // back within the grace
        assertThat(check(split(), punches("07:00", "11:00", "17:04", "21:00"), null)).isNull();
        // never left for the gap (an odd count of punches by 17:05: present)
        assertThat(check(split(), punches("07:00", "21:00"), null)).isNull();
        // arrived only in the second block: that is the late arrival, not a late return
        assertThat(check(split(), punches("17:30"), null)).isNull();
        // not a split shift
        assertThat(check(fixed(), punches("08:00", "12:00", "13:30"), null)).isNull();
    }

    @Test
    void todayAMemberNotBackAfterTheGraceIsLateAndAPastDayWithoutReturnIsAbsentTime() {
        List<Punch> left = punches("07:00", "11:00");
        assertThat(check(split(), left, D.atTime(17, 10))).isEqualTo(new LateReturn(D.atTime(17, 0), null));
        assertThat(check(split(), left, D.atTime(17, 4))).isNull();
        assertThat(check(split(), left, D.atTime(16, 0))).isNull();
        // past day (or the block is over): the missing block is absent time, as in daily processing
        assertThat(check(split(), left, null)).isNull();
        assertThat(check(split(), left, D.atTime(21, 30))).isNull();
    }
}
