package vn.yourhrm.core.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** Working-time arithmetic of workflow SLAs (BR-CORE-057). */
class SlaCalendarTest {

    private final SlaCalendar weekdays = new SlaCalendar(d -> d.getDayOfWeek() != DayOfWeek.SATURDAY
            && d.getDayOfWeek() != DayOfWeek.SUNDAY && !d.equals(LocalDate.of(2026, 12, 25)));

    private static Instant vn(int y, int m, int d, int h, int min) {
        return LocalDateTime.of(y, m, d, h, min).atZone(SlaCalendar.ZONE).toInstant();
    }

    @Test
    void addsHoursWithinTheMorning() {
        // Monday 2026-12-21 09:00 + 2 h = 11:00
        assertThat(weekdays.addWorkingHours(vn(2026, 12, 21, 9, 0), 2)).isEqualTo(vn(2026, 12, 21, 11, 0));
    }

    @Test
    void skipsTheLunchBreak() {
        // 11:00 + 2 h = 12:00 then 13:00..14:00
        assertThat(weekdays.addWorkingHours(vn(2026, 12, 21, 11, 0), 2)).isEqualTo(vn(2026, 12, 21, 14, 0));
    }

    @Test
    void startsAtTheNextWorkingPeriodOutsideWorkingHours() {
        // Monday 18:30 + 1 h = Tuesday 09:00; Monday 06:00 + 1 h = 09:00
        assertThat(weekdays.addWorkingHours(vn(2026, 12, 21, 18, 30), 1)).isEqualTo(vn(2026, 12, 22, 9, 0));
        assertThat(weekdays.addWorkingHours(vn(2026, 12, 21, 6, 0), 1)).isEqualTo(vn(2026, 12, 21, 9, 0));
    }

    @Test
    void skipsWeekendsAndHolidays() {
        // Thursday 2026-12-24 16:00 + 2 h: 1 h on Thursday, Friday 25 is a holiday, then Monday 28 08:00..09:00
        assertThat(weekdays.addWorkingHours(vn(2026, 12, 24, 16, 0), 2)).isEqualTo(vn(2026, 12, 28, 9, 0));
    }

    @Test
    void sixteenHoursAreTwoWorkingDays() {
        assertThat(weekdays.addWorkingHours(vn(2026, 12, 21, 8, 0), 16)).isEqualTo(vn(2026, 12, 22, 17, 0));
    }

    @Test
    void countsWorkingHoursBetween() {
        assertThat(weekdays.workingHoursBetween(vn(2026, 12, 21, 11, 0), vn(2026, 12, 21, 14, 0))).isEqualTo(2.0);
        assertThat(weekdays.workingHoursBetween(vn(2026, 12, 24, 16, 0), vn(2026, 12, 28, 9, 0))).isEqualTo(2.0);
        assertThat(weekdays.workingHoursBetween(vn(2026, 12, 22, 9, 0), vn(2026, 12, 21, 9, 0))).isZero();
    }
}
