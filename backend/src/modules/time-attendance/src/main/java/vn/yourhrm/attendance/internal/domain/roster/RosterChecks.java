package vn.yourhrm.attendance.internal.domain.roster;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Roster validation of one employment (BR-ATT-018, BLLĐ 2019 Art. 105, 110, 111 {@code [verify-legal]}): the time
 * rules that only need the planned days. Every limit comes from the legal parameter pack; a {@code null} limit means
 * the parameter is missing and its check is skipped (the caller reports the missing key).
 *
 * <ul>
 *   <li>{@code rest-between-shifts}: less than the minimum rest between the end of a shift and the start of the next
 *       (VN-04, default 12 h); {@code shift-overlap} when two planned shifts overlap. Blocking.</li>
 *   <li>{@code weekly-rest-missing}: a 7-day window without a rest of the weekly minimum (VN-05, default 24 h in a
 *       row); {@code monthly-rest-below-average}: fewer days off in the roster than the monthly minimum (default 4 per
 *       30 days) prorated to the roster's span, rounded down. Both blocking (D-ta-dev1-02, Dev1 ta-p2-r2): publishing
 *       anyway needs {@code att.roster.override} and a reason. Rotating patterns still only warn when saved
 *       ({@code RotationRules}).</li>
 *   <li>{@code day-hours-over-max}: more planned normal hours on a day than the weekly-regime maximum (10 h), blocking;
 *       {@code day-hours-weekly-regime}: above the daily maximum (8 h) but within 10 h, a warning, not raised when the
 *       legal entity counts normal hours per week (setting {@code att.weekly_hours_regime}, D-ta-dev1-08).</li>
 *   <li>{@code week-hours-over-max}: more than the weekly maximum (48 h) in a calendar week (Monday to Sunday).
 *       Blocking.</li>
 * </ul>
 * Only findings that touch a day of the roster are reported; the planned days around it (the pattern, other rosters)
 * are read so that the first and last days are judged with their neighbours.
 */
public final class RosterChecks {

    public enum Severity { BLOCKING, WARNING }

    /** One finding; {@code employmentId} and {@code workDate} are null for roster-wide ones (a missing parameter). */
    public record Finding(UUID employmentId, LocalDate workDate, String code, Severity severity, String message) {

        public boolean blocking() {
            return severity == Severity.BLOCKING;
        }
    }

    /**
     * One planned day of the employment.
     *
     * @param work  a WORK day with a shift; {@code start}/{@code end} are the shift's span (end after start, the next
     *              day for a night shift), {@code hours} its normal working hours
     * @param inRoster the day belongs to the roster being validated (findings are reported on those days only)
     */
    public record Day(LocalDate date, boolean work, LocalDateTime start, LocalDateTime end, BigDecimal hours,
            boolean inRoster) {

        public static Day rest(LocalDate date, boolean inRoster) {
            return new Day(date, false, null, null, BigDecimal.ZERO, inRoster);
        }
    }

    /**
     * The legal limits; a null value = the parameter is missing, its check is skipped. {@code weeklyHoursRegime}: the
     * legal entity counts normal hours per week (BLLĐ 2019 Art. 105(2), D-ta-dev1-08), so up to
     * {@code maxDayHoursWeekly} a day is no finding.
     */
    public record Limits(BigDecimal minRestHours, BigDecimal weeklyRestHours, BigDecimal monthlyRestDays,
            BigDecimal maxDayHours, BigDecimal maxDayHoursWeekly, BigDecimal maxWeekHours, boolean weeklyHoursRegime) {

        /** Daily regime (normal hours counted per day). */
        public Limits(BigDecimal minRestHours, BigDecimal weeklyRestHours, BigDecimal monthlyRestDays,
                BigDecimal maxDayHours, BigDecimal maxDayHoursWeekly, BigDecimal maxWeekHours) {
            this(minRestHours, weeklyRestHours, monthlyRestDays, maxDayHours, maxDayHoursWeekly, maxWeekHours, false);
        }
    }

    private RosterChecks() {
    }

    /**
     * Findings of {@code employmentId} over its planned {@code days} (one per date, any order); the roster spans
     * {@code [rosterStart, rosterEnd]}.
     */
    public static List<Finding> check(UUID employmentId, List<Day> days, LocalDate rosterStart, LocalDate rosterEnd,
            Limits l) {
        Map<LocalDate, Day> byDate = new TreeMap<>();
        days.forEach(d -> byDate.put(d.date(), d));
        List<Finding> out = new ArrayList<>();
        restBetweenShifts(employmentId, byDate, l, out);
        dayHours(employmentId, byDate, l, out);
        weekHours(employmentId, byDate, rosterStart, rosterEnd, l, out);
        weeklyRest(employmentId, byDate, rosterStart, rosterEnd, l, out);
        return out;
    }

    private static void restBetweenShifts(UUID emp, Map<LocalDate, Day> days, Limits l, List<Finding> out) {
        List<Day> work = days.values().stream().filter(Day::work).sorted(Comparator.comparing(Day::start)).toList();
        for (int i = 1; i < work.size(); i++) {
            Day prev = work.get(i - 1);
            Day next = work.get(i);
            if (!prev.inRoster() && !next.inRoster()) {
                continue;
            }
            LocalDate on = next.inRoster() ? next.date() : prev.date();
            long gapMin = Duration.between(prev.end(), next.start()).toMinutes();
            if (gapMin < 0) {
                out.add(new Finding(emp, on, "shift-overlap", Severity.BLOCKING, "The shift of " + next.date()
                        + " starts before the shift of " + prev.date() + " ends"));
            } else if (l.minRestHours() != null && BigDecimal.valueOf(gapMin).compareTo(minutes(l.minRestHours())) < 0) {
                out.add(new Finding(emp, on, "rest-between-shifts", Severity.BLOCKING, "Only " + hours(gapMin)
                        + " h of rest between the shift of " + prev.date() + " and the shift of " + next.date()
                        + " (minimum " + l.minRestHours().stripTrailingZeros().toPlainString() + " h) [verify-legal]"));
            }
        }
    }

    private static void dayHours(UUID emp, Map<LocalDate, Day> days, Limits l, List<Finding> out) {
        for (Day d : days.values()) {
            if (!d.inRoster() || !d.work()) {
                continue;
            }
            if (l.maxDayHoursWeekly() != null && d.hours().compareTo(l.maxDayHoursWeekly()) > 0) {
                out.add(new Finding(emp, d.date(), "day-hours-over-max", Severity.BLOCKING, plain(d.hours())
                        + " normal hours planned, above " + plain(l.maxDayHoursWeekly()) + " h a day [verify-legal]"));
            } else if (!l.weeklyHoursRegime() && l.maxDayHours() != null
                    && d.hours().compareTo(l.maxDayHours()) > 0) {
                out.add(new Finding(emp, d.date(), "day-hours-weekly-regime", Severity.WARNING, plain(d.hours())
                        + " normal hours planned, above " + plain(l.maxDayHours()) + " h a day: allowed only when "
                        + "normal hours are counted per week [verify-legal]"));
            }
        }
    }

    private static void weekHours(UUID emp, Map<LocalDate, Day> days, LocalDate from, LocalDate to, Limits l,
            List<Finding> out) {
        if (l.maxWeekHours() == null) {
            return;
        }
        for (LocalDate monday = from.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)); !monday.isAfter(to);
                monday = monday.plusWeeks(1)) {
            BigDecimal sum = BigDecimal.ZERO;
            for (int k = 0; k < 7; k++) {
                Day d = days.get(monday.plusDays(k));
                if (d != null && d.work()) {
                    sum = sum.add(d.hours());
                }
            }
            if (sum.compareTo(l.maxWeekHours()) > 0) {
                LocalDate on = monday.isBefore(from) ? from : monday;
                out.add(new Finding(emp, on, "week-hours-over-max", Severity.BLOCKING, plain(sum)
                        + " normal hours planned in the week of " + monday + ", above " + plain(l.maxWeekHours())
                        + " h [verify-legal]"));
            }
        }
    }

    private static void weeklyRest(UUID emp, Map<LocalDate, Day> days, LocalDate from, LocalDate to, Limits l,
            List<Finding> out) {
        long span = to.toEpochDay() - from.toEpochDay() + 1;
        long restDays = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            Day day = days.get(d);
            if (day == null || !day.work()) {
                restDays++;
            }
        }
        // the monthly minimum prorated to the span and rounded down, so that a short roster of a legal 6-on-1-off
        // pattern is not refused for the days it happens not to contain (the weekly window judges those)
        boolean averageMet = l.monthlyRestDays() != null && restDays >= l.monthlyRestDays()
                .multiply(BigDecimal.valueOf(span)).divide(BigDecimal.valueOf(30), 0, java.math.RoundingMode.FLOOR)
                .longValue();
        if (l.monthlyRestDays() != null && !averageMet && span >= 7) {
            out.add(new Finding(emp, from, "monthly-rest-below-average", Severity.BLOCKING, restDays
                    + " day(s) off in " + span + " days is below " + plain(l.monthlyRestDays())
                    + " per 30 days [verify-legal]"));
        }
        if (l.weeklyRestHours() == null) {
            return;
        }
        long needMin = minutes(l.weeklyRestHours()).longValue();
        // windows [s, s + 7 days) that contain a roster day; a run of failing windows is reported once
        boolean previousFailed = false;
        LocalDate first = span >= 7 ? from : to.minusDays(6);
        LocalDate last = span >= 7 ? to.minusDays(6) : from;
        for (LocalDate s = first; !s.isAfter(last); s = s.plusDays(1)) {
            boolean failed = longestFreeMinutes(days, s) < needMin;
            if (failed && !previousFailed) {
                out.add(new Finding(emp, s.isBefore(from) ? from : s, "weekly-rest-missing", Severity.BLOCKING,
                        "No rest of " + plain(l.weeklyRestHours()) + " h in a row in the 7 days from " + s
                                + (averageMet ? " (the day-off average of the roster is met)" : "")
                                + " [verify-legal]"));
            }
            previousFailed = failed;
        }
    }

    /** The longest stretch without a planned shift in {@code [s 00:00, s + 7 days 00:00)}, in minutes. */
    static long longestFreeMinutes(Map<LocalDate, Day> days, LocalDate s) {
        LocalDateTime winStart = s.atStartOfDay();
        LocalDateTime winEnd = s.plusDays(7).atStartOfDay();
        List<Day> work = days.values().stream().filter(Day::work)
                .filter(d -> d.end().isAfter(winStart) && d.start().isBefore(winEnd))
                .sorted(Comparator.comparing(Day::start)).toList();
        long best = 0;
        LocalDateTime cursor = winStart;
        for (Day d : work) {
            if (d.start().isAfter(cursor)) {
                best = Math.max(best, Duration.between(cursor, d.start()).toMinutes());
            }
            if (d.end().isAfter(cursor)) {
                cursor = d.end();
            }
        }
        if (winEnd.isAfter(cursor)) {
            best = Math.max(best, Duration.between(cursor, winEnd).toMinutes());
        }
        return best;
    }

    private static BigDecimal minutes(BigDecimal hours) {
        return hours.multiply(BigDecimal.valueOf(60));
    }

    private static String hours(long minutes) {
        return plain(BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 2, java.math.RoundingMode.HALF_UP));
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
