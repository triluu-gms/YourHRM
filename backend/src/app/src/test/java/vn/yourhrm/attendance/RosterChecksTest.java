package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks.Day;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks.Finding;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks.Limits;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks.Severity;

/** Roster validation rules (BR-ATT-018): rest between shifts, weekly rest, daily and weekly hours. */
class RosterChecksTest {

    static final UUID EMP = UUID.randomUUID();
    static final LocalDate MON = LocalDate.of(2027, 1, 4);
    static final Limits VN = new Limits(bd(12), bd(24), bd(4), bd(8), bd(10), bd(48));

    static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v);
    }

    static Day shift(LocalDate d, String start, String end, double hours) {
        LocalTime s = LocalTime.parse(start);
        LocalTime e = LocalTime.parse(end);
        return new Day(d, true, d.atTime(s), (e.isAfter(s) ? d : d.plusDays(1)).atTime(e), bd(hours), true);
    }

    /** {@code n} days from Monday: "D" = 08-17 (8h), "N" = 22-06 (8h), "L" = 07-19 (11h), "H" = 07-17 (9h), "E" = 06-14 (8h), "-" = rest. */
    static List<Day> week(String codes) {
        List<Day> out = new ArrayList<>();
        for (int i = 0; i < codes.length(); i++) {
            LocalDate d = MON.plusDays(i);
            out.add(switch (codes.charAt(i)) {
                case 'D' -> shift(d, "08:00", "17:00", 8);
                case 'N' -> shift(d, "22:00", "06:00", 8);
                case 'L' -> shift(d, "07:00", "19:00", 11);
                case 'H' -> shift(d, "07:00", "17:00", 9);
                case 'E' -> shift(d, "06:00", "14:00", 8);
                default -> Day.rest(d, true);
            });
        }
        return out;
    }

    static List<String> codes(List<Finding> f) {
        return f.stream().map(Finding::code).toList();
    }

    @Test
    void aNormalOfficeWeekHasNoFinding() {
        List<Day> days = week("DDDDDD-DDDDDD-");
        assertThat(RosterChecks.check(EMP, days, MON, MON.plusDays(13), VN)).isEmpty();
    }

    @Test
    void lessThanTwelveHoursBetweenANightAndADayShiftIsBlocking() {
        // Monday night 22-06, Tuesday 08-17: 2 h of rest
        List<Day> days = week("ND-----");
        List<Finding> f = RosterChecks.check(EMP, days, MON, MON.plusDays(6), VN);
        assertThat(codes(f)).contains("rest-between-shifts");
        Finding rest = f.stream().filter(x -> x.code().equals("rest-between-shifts")).findFirst().orElseThrow();
        assertThat(rest.workDate()).isEqualTo(MON.plusDays(1));
        assertThat(rest.severity()).isEqualTo(Severity.BLOCKING);
    }

    @Test
    void sevenWorkingDaysWithoutWeeklyRestAreBlockingEvenWhenTheMonthlyAverageIsMet() {
        // D-ta-dev1-02 (Dev1 ta-p2-r2): VN-05 blocks publication; the Art. 111(1) average no longer softens it
        // 14-day roster: 10 days in a row, then 4 off: the average is met, the weekly rest is not
        List<Day> rotating = week("DDDDDDDDDD----");
        List<Finding> f = RosterChecks.check(EMP, rotating, MON, MON.plusDays(13), VN);
        Finding weekly = f.stream().filter(x -> x.code().equals("weekly-rest-missing")).findFirst().orElseThrow();
        assertThat(weekly.severity()).isEqualTo(Severity.BLOCKING);
        assertThat(weekly.message()).contains("average of the roster is met");
        assertThat(codes(f)).doesNotContain("monthly-rest-below-average");

        // 14 days with one day off: the weekly rest is missing once, blocking
        List<Day> tight = week("DDDDDDDDDDDDD-");
        List<Finding> g = RosterChecks.check(EMP, tight, MON, MON.plusDays(13), VN);
        assertThat(g).filteredOn(x -> x.code().equals("weekly-rest-missing"))
                .allMatch(x -> x.severity() == Severity.BLOCKING).hasSize(1);
        assertThat(codes(g)).contains("week-hours-over-max");
    }

    @Test
    void fewerDaysOffThanTheMonthlyAverageAreBlockingAndProratedDownForShortRosters() {
        // 30 days of early (06-14) and night (22-06) shifts: the early-to-night change gives 32 h of rest each
        // week, but only 3 calendar days off (< 4 per 30 days)
        String cycle = "EEENNNN-";
        List<Day> days = week((cycle + cycle + cycle + cycle).substring(0, 30));
        List<Finding> f = RosterChecks.check(EMP, days, MON, MON.plusDays(29), VN);
        assertThat(codes(f)).doesNotContain("weekly-rest-missing");
        assertThat(f).filteredOn(x -> x.code().equals("monthly-rest-below-average")).singleElement()
                .satisfies(x -> assertThat(x.severity()).isEqualTo(Severity.BLOCKING));

        // a 13-day roster of a 6-on-1-off week with a single Sunday: 4 x 13 / 30 rounded down = 1, met
        List<Day> office = week("DDDDDD-DDDDDD");
        assertThat(codes(RosterChecks.check(EMP, office, MON, MON.plusDays(12), VN)))
                .doesNotContain("monthly-rest-below-average", "weekly-rest-missing");
    }

    @Test
    void dailyHoursAboveEightAreAWarningAndAboveTenBlocking() {
        List<Day> days = week("HL-----");
        List<Finding> f = RosterChecks.check(EMP, days, MON, MON.plusDays(6), VN);
        assertThat(f).filteredOn(x -> x.code().equals("day-hours-weekly-regime")).singleElement()
                .satisfies(x -> assertThat(x.workDate()).isEqualTo(MON));
        assertThat(f).filteredOn(x -> x.code().equals("day-hours-over-max")).singleElement()
                .satisfies(x -> assertThat(x.severity()).isEqualTo(Severity.BLOCKING));
    }

    @Test
    void weeklyHoursCountTheWholeCalendarWeekAndMissingLimitsSkipTheirCheck() {
        // roster Thursday..Sunday only, the Monday..Wednesday before come from the pattern (not in the roster)
        List<Day> days = new ArrayList<>(week("LLLLLL-"));
        for (int i = 0; i < 3; i++) {
            Day d = days.get(i);
            days.set(i, new Day(d.date(), d.work(), d.start(), d.end(), d.hours(), false));
        }
        List<Finding> f = RosterChecks.check(EMP, days, MON.plusDays(3), MON.plusDays(6), VN);
        assertThat(f).filteredOn(x -> x.code().equals("week-hours-over-max")).singleElement()
                .satisfies(x -> assertThat(x.workDate()).isEqualTo(MON.plusDays(3)));
        // the days outside the roster get no daily finding
        assertThat(f).filteredOn(x -> x.code().equals("day-hours-over-max")).hasSize(3);

        Limits none = new Limits(null, null, null, null, null, null);
        assertThat(RosterChecks.check(EMP, days, MON.plusDays(3), MON.plusDays(6), none)).isEmpty();
    }

    @Test
    void overlappingShiftsAreReported() {
        List<Day> days = List.of(shift(MON, "22:00", "08:00", 8), shift(MON.plusDays(1), "07:00", "15:00", 8));
        assertThat(codes(RosterChecks.check(EMP, days, MON, MON.plusDays(1), VN))).contains("shift-overlap");
    }
}
