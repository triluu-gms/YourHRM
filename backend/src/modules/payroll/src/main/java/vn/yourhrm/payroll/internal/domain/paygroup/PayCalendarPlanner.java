package vn.yourhrm.payroll.internal.domain.paygroup;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Generates the periods of one calendar year of a monthly pay group (BR-PAY-008, US-PAY-019). Pure: the working-day
 * calendar is passed in, there is no clock.
 *
 * <p>Per period labelled month M ({@code period_month} = the 1st of M):
 * <ul>
 * <li>Boundaries: with start day 1 the calendar month; with start day d &gt; 1, from day d of M-1 to day d-1 of M
 * (e.g. 26/12 - 25/01 is January). Consecutive periods are contiguous.</li>
 * <li>Attendance cut-off: the last date on or before the period end whose day is the cut-off day (clamped to the
 * month's length); none configured = the period end.</li>
 * <li>OT period: with an OT cut-off day, from the day after the previous period's OT cut-off to this period's OT
 * cut-off (same rule); otherwise the period itself.</li>
 * <li>Pay date: the pay day (clamped) in the month the period ends, or the following month (offset 1). Not moved off
 * weekends or holidays: a warning is given instead.</li>
 * <li>T&amp;A close and approval deadlines: period end + N working days (X-03); N = 0 is the period end itself.</li>
 * <li>Standard-day method and value: copied from the group (BR-PAY-009); a later method change applies only to
 * periods not yet used by a run.</li>
 * </ul>
 */
public final class PayCalendarPlanner {

    /** Working days of the legal entity (weekdays that are not a holiday of its calendar). */
    @FunctionalInterface
    public interface WorkingDays {
        boolean isWorkingDay(LocalDate date);
    }

    /** One planned period; {@code periodEnd}, {@code otPeriodEnd} inclusive. */
    public record PlannedPeriod(LocalDate periodMonth, LocalDate periodStart, LocalDate periodEnd,
            LocalDate attendanceCutoffDate, LocalDate otPeriodStart, LocalDate otPeriodEnd,
            LocalDate attCloseDeadline, LocalDate approvalDeadline, LocalDate payDate, StdDayMethod stdDayMethod,
            BigDecimal stdDayValue, List<String> warnings) {

        public PlannedPeriod {
            warnings = List.copyOf(warnings);
        }
    }

    /** Pay date earlier than the approval deadline: the run cannot be approved in time. */
    public static final String PAY_DATE_BEFORE_APPROVAL = "pay-date-before-approval-deadline";

    /** Pay date on a weekend or holiday of the legal entity. */
    public static final String PAY_DATE_NOT_WORKING_DAY = "pay-date-not-working-day";

    /** A deadline is searched at most this many calendar days after the period end. */
    private static final int MAX_SCAN_DAYS = 120;

    private PayCalendarPlanner() {
    }

    /** The 12 periods of {@code year}, January first. */
    public static List<PlannedPeriod> year(PayGroupSpec g, int year, WorkingDays workingDays) {
        Objects.requireNonNull(workingDays, "workingDays");
        List<PlannedPeriod> out = new ArrayList<>(12);
        for (int m = 1; m <= 12; m++) {
            out.add(period(g, YearMonth.of(year, m), workingDays));
        }
        return out;
    }

    /** The period labelled {@code month}. */
    public static PlannedPeriod period(PayGroupSpec g, YearMonth month, WorkingDays workingDays) {
        LocalDate start = start(g, month);
        LocalDate end = start(g, month.plusMonths(1)).minusDays(1);
        LocalDate attCut = g.attendanceCutoffDay() == null ? end : cutoff(g.attendanceCutoffDay(), end);
        if (attCut.isBefore(start)) {
            attCut = end;
        }
        LocalDate otStart = start;
        LocalDate otEnd = end;
        if (g.otCutoffDay() != null) {
            otEnd = cutoff(g.otCutoffDay(), end);
            LocalDate previousEnd = start.minusDays(1);
            otStart = cutoff(g.otCutoffDay(), previousEnd).plusDays(1);
        }
        YearMonth payMonth = YearMonth.from(end).plusMonths(g.payDayMonthOffset());
        LocalDate payDate = payMonth.atDay(Math.min(g.payDay(), payMonth.lengthOfMonth()));
        if (payDate.isBefore(start)) {
            payDate = start;
        }
        LocalDate attClose = plusWorkingDays(end, g.attCloseOffsetWd(), workingDays);
        LocalDate approval = plusWorkingDays(end, g.approvalOffsetWd(), workingDays);
        List<String> warnings = new ArrayList<>(2);
        if (payDate.isBefore(approval)) {
            warnings.add(PAY_DATE_BEFORE_APPROVAL);
        }
        if (!workingDays.isWorkingDay(payDate)) {
            warnings.add(PAY_DATE_NOT_WORKING_DAY);
        }
        return new PlannedPeriod(month.atDay(1), start, end, attCut, otStart, otEnd, attClose, approval, payDate,
                g.stdDayMethod(), g.stdDayValue(), warnings);
    }

    /** First day of the period labelled {@code month}. */
    static LocalDate start(PayGroupSpec g, YearMonth month) {
        return g.periodStartDay() == 1 ? month.atDay(1) : month.minusMonths(1).atDay(g.periodStartDay());
    }

    /** The period with another standard-day method (the rest unchanged). */
    public static PlannedPeriod withMethod(PlannedPeriod p, StdDayMethod method, BigDecimal value) {
        return new PlannedPeriod(p.periodMonth(), p.periodStart(), p.periodEnd(), p.attendanceCutoffDate(),
                p.otPeriodStart(), p.otPeriodEnd(), p.attCloseDeadline(), p.approvalDeadline(), p.payDate(), method,
                value, p.warnings());
    }

    /** The last date on or before {@code notAfter} whose day of month is {@code day} (clamped to the month). */
    public static LocalDate cutoff(int day, LocalDate notAfter) {
        YearMonth ym = YearMonth.from(notAfter);
        LocalDate d = ym.atDay(Math.min(day, ym.lengthOfMonth()));
        if (d.isAfter(notAfter)) {
            YearMonth prev = ym.minusMonths(1);
            d = prev.atDay(Math.min(day, prev.lengthOfMonth()));
        }
        return d;
    }

    /** {@code from} + {@code n} working days; {@code n = 0} returns {@code from}. */
    public static LocalDate plusWorkingDays(LocalDate from, int n, WorkingDays workingDays) {
        LocalDate d = from;
        int left = n;
        int scanned = 0;
        while (left > 0) {
            d = d.plusDays(1);
            if (++scanned > MAX_SCAN_DAYS) {
                throw new IllegalStateException("No " + n + " working days within " + MAX_SCAN_DAYS + " days after "
                        + from);
            }
            if (workingDays.isWorkingDay(d)) {
                left--;
            }
        }
        return d;
    }
}
