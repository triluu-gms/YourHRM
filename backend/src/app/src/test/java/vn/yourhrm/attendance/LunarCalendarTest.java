package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import vn.yourhrm.attendance.internal.domain.holiday.LunarCalendar;
import vn.yourhrm.attendance.internal.domain.holiday.LunarCalendar.LunarDate;
import vn.yourhrm.attendance.internal.domain.holiday.VnLunarHolidays;
import vn.yourhrm.attendance.internal.domain.holiday.VnLunarHolidays.Line;

/**
 * Lunar ↔ solar conversion of the Vietnamese calendar (BR-ATT-002, review 2026-12-07 §3.3) against published dates,
 * and the draft of the lunar-based holidays of a year.
 */
class LunarCalendarTest {

    /**
     * Tết Nguyên Đán (1/1 âm lịch) in Vietnam; 2026–2029 are dates the review asked to verify. 2030: see
     * {@link #tet2030DiffersFromChina()}.
     */
    @ParameterizedTest
    @CsvSource({
            "2026, 2026-02-17", "2027, 2027-02-06", "2028, 2028-01-26", "2029, 2029-02-13",
            "2020, 2020-01-25", "2021, 2021-02-12", "2022, 2022-02-01", "2023, 2023-01-22", "2024, 2024-02-10",
            "2025, 2025-01-29"})
    void tet(int year, LocalDate expected) {
        assertThat(LunarCalendar.tet(year)).isEqualTo(expected);
        assertThat(LunarCalendar.toLunar(expected)).isEqualTo(new LunarDate(1, 1, year, false));
        // the day before is the last day of tháng Chạp of the previous lunar year
        LunarDate eve = LunarCalendar.toLunar(expected.minusDays(1));
        assertThat(eve.month()).isEqualTo(12);
        assertThat(eve.year()).isEqualTo(year - 1);
        assertThat(eve.day()).isIn(29, 30);
    }

    /** Giỗ Tổ Hùng Vương, 10/3 âm lịch (2023 has a leap month 2, 2025 a leap month 6). */
    @ParameterizedTest
    @CsvSource({"2023, 2023-04-29", "2024, 2024-04-18", "2025, 2025-04-07", "2026, 2026-04-26"})
    void hungKings(int year, LocalDate expected) {
        assertThat(LunarCalendar.toSolar(10, 3, year, false)).isEqualTo(expected);
    }

    /**
     * The review listed Tết 2030 as 2030-02-03, which is the Chinese (UTC+8) date. The new moon is at 16:07 UTC on
     * 2 February 2030 (NASA GSFC phase table), i.e. 23:07 in Vietnam: the Vietnamese lunar year starts on 2 February.
     */
    @Test
    void tet2030DiffersFromChina() {
        assertThat(LunarCalendar.tet(2030)).isEqualTo(LocalDate.of(2030, 2, 2));
        assertThat(LunarCalendar.toSolar(1, 1, 2030, false, 8)).isEqualTo(LocalDate.of(2030, 2, 3));
    }

    /** Vietnam (UTC+7) and China (UTC+8) differ when the new moon falls between 23:00 and 24:00 Vietnam time. */
    @Test
    void timeZoneMatters() {
        assertThat(LunarCalendar.toSolar(1, 1, 1985, false, 7)).isEqualTo(LocalDate.of(1985, 1, 21));
        assertThat(LunarCalendar.toSolar(1, 1, 1985, false, 8)).isEqualTo(LocalDate.of(1985, 2, 20));
        assertThat(LunarCalendar.toSolar(1, 1, 2007, false, 7)).isEqualTo(LocalDate.of(2007, 2, 17));
        assertThat(LunarCalendar.toSolar(1, 1, 2007, false, 8)).isEqualTo(LocalDate.of(2007, 2, 18));
    }

    @Test
    void leapMonths() {
        assertThat(LunarCalendar.leapMonth(2020, 7)).isEqualTo(OptionalInt.of(4));
        assertThat(LunarCalendar.leapMonth(2023, 7)).isEqualTo(OptionalInt.of(2));
        assertThat(LunarCalendar.leapMonth(2024, 7)).isEmpty();
        assertThat(LunarCalendar.leapMonth(2025, 7)).isEqualTo(OptionalInt.of(6));
        // the leap month follows its regular month
        LocalDate regular = LunarCalendar.toSolar(1, 2, 2023, false);
        LocalDate leap = LunarCalendar.toSolar(1, 2, 2023, true);
        assertThat(leap).isAfter(regular);
        assertThat(LunarCalendar.toSolar(1, 3, 2023, false)).isAfter(leap);
        assertThat(LunarCalendar.toLunar(leap)).isEqualTo(new LunarDate(1, 2, 2023, true));
    }

    @Test
    void refusesDatesThatDoNotExist() {
        assertThatThrownBy(() -> LunarCalendar.toSolar(1, 3, 2024, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LunarCalendar.toSolar(1, 13, 2024, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LunarCalendar.toSolar(1, 1, 1700, false))
                .isInstanceOf(IllegalArgumentException.class);
        // a 29-day month has no day 30: the day before Tết 2026 is 29 tháng Chạp
        assertThat(LunarCalendar.toLunar(LocalDate.of(2026, 2, 16)).day()).isEqualTo(29);
        assertThatThrownBy(() -> LunarCalendar.toSolar(30, 12, 2025, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** Every day of 1900–2100 converts to a lunar date and back to itself; lunar days advance by one. */
    @Test
    void roundTrip() {
        LunarDate prev = null;
        for (LocalDate d = LocalDate.of(1900, 1, 1); d.isBefore(LocalDate.of(2101, 1, 1)); d = d.plusDays(1)) {
            LunarDate l = LunarCalendar.toLunar(d);
            assertThat(LunarCalendar.toSolar(l.day(), l.month(), l.year(), l.leap())).as("%s", d).isEqualTo(d);
            if (prev != null && l.day() != 1) {
                assertThat(l.day()).as("%s", d).isEqualTo(prev.day() + 1);
            }
            if (l.day() == 1 && prev != null) {
                assertThat(prev.day()).as("%s", d).isIn(29, 30);
            }
            prev = l;
        }
    }

    @Test
    void draftOf2026() {
        List<Line> lines = VnLunarHolidays.generate(2026, 1);
        assertThat(lines).extracting(Line::holidayDate).containsExactly(LocalDate.of(2026, 2, 16),
                LocalDate.of(2026, 2, 17), LocalDate.of(2026, 2, 18), LocalDate.of(2026, 2, 19),
                LocalDate.of(2026, 2, 20), LocalDate.of(2026, 4, 26));
        assertThat(lines.getFirst().lunarMonth()).isEqualTo(12);
        assertThat(lines.getFirst().lunarDay()).isEqualTo(29);
        assertThat(lines.get(1).nameVi()).isEqualTo("Tết Âm lịch (1/1 âm lịch)");
        assertThat(lines.getLast().holidayCode()).isEqualTo("HUNG_KINGS");
        assertThat(lines).allMatch(l -> l.legalRef().contains("[verify-legal]"));

        assertThat(VnLunarHolidays.generate(2027, 2)).extracting(Line::holidayDate).startsWith(
                LocalDate.of(2027, 2, 4), LocalDate.of(2027, 2, 5), LocalDate.of(2027, 2, 6));
        assertThatThrownBy(() -> VnLunarHolidays.generate(2026, 5)).isInstanceOf(IllegalArgumentException.class);
    }
}
