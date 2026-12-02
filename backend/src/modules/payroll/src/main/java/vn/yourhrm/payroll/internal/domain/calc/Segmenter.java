package vn.yourhrm.payroll.internal.domain.calc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.AttendanceLine;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Period;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;

/**
 * Splits the employed part of a period into segments (BR-PAY-024, US-PAY-046): a segment starts at the period start
 * or hire date, at every salary-record version boundary and at every legal-parameter change. Each segment gets its
 * standard days and the Attendance Result quantities that fall into it; a T&amp;A line spanning several segments is
 * split by calendar days.
 *
 * <p>Days per segment (BR-PAY-022/023/030/031):
 * <ul>
 * <li>with a timesheet: worked = {@code WORKED_DAYS}, leave = {@code PAID_LEAVE_DAYS.*} + {@code HOLIDAY_DAYS},
 * unpaid = {@code UNPAID_DAYS.*}, SI leave = {@code SI_LEAVE_DAYS.*} (paid by BHXH, never by the employer);</li>
 * <li>without one (simulation, salary-only payroll): worked = the segment's share of the standard days by the legal
 * entity's working days, nothing else.</li>
 * </ul>
 */
final class Segmenter {

    static final int SCALE = 6;

    /** A segment being calculated: its dates, salary version and quantities. */
    record Slice(LocalDate from, LocalDate to, SalaryTerms salary, BigDecimal stdDays, BigDecimal workedDays,
            BigDecimal leaveDays, BigDecimal unpaidDays, BigDecimal siLeaveDays, Map<String, BigDecimal> attendance,
            Map<String, BigDecimal> nightOtAfterDay, List<String> reasons) {

        BigDecimal paidDays() {
            return workedDays.add(leaveDays);
        }

        long calendarDays() {
            return ChronoUnit.DAYS.between(from, to) + 1;
        }
    }

    private Segmenter() {
    }

    static List<Slice> split(Period p, LocalDate hire, LocalDate end, List<SalaryTerms> salaries,
            List<AttendanceLine> attendance) {
        LocalDate first = hire != null && hire.isAfter(p.start()) ? hire : p.start();
        LocalDate last = end != null && end.isBefore(p.end()) ? end : p.end();
        if (first.isAfter(last)) {
            return List.of();
        }
        TreeMap<LocalDate, List<String>> starts = new TreeMap<>();
        starts.computeIfAbsent(first, d -> new ArrayList<>()).add(first.equals(p.start()) ? "PERIOD_START" : "HIRE");
        for (SalaryTerms s : salaries) {
            mark(starts, s.validFrom(), first, last, "SALARY");
            if (s.validTo() != null) {
                mark(starts, s.validTo(), first, last, "SALARY");
            }
        }
        for (LocalDate d : p.legalChanges()) {
            mark(starts, d, first, last, "LEGAL");
        }
        boolean timesheet = !attendance.isEmpty();
        long periodWorking = workingDays(p, p.start(), p.end());
        long periodCalendar = ChronoUnit.DAYS.between(p.start(), p.end()) + 1;

        List<Slice> out = new ArrayList<>();
        List<LocalDate> keys = new ArrayList<>(starts.keySet());
        for (int i = 0; i < keys.size(); i++) {
            LocalDate from = keys.get(i);
            LocalDate to = i + 1 < keys.size() ? keys.get(i + 1).minusDays(1) : last;
            SalaryTerms salary = salaries.stream()
                    .filter(s -> !s.validFrom().isAfter(from) && (s.validTo() == null || s.validTo().isAfter(from)))
                    .reduce((a, b) -> b).orElse(null);
            BigDecimal std = periodWorking > 0
                    ? p.stdDays().multiply(BigDecimal.valueOf(workingDays(p, from, to)))
                            .divide(BigDecimal.valueOf(periodWorking), SCALE, RoundingMode.HALF_UP)
                    : p.stdDays().multiply(BigDecimal.valueOf(ChronoUnit.DAYS.between(from, to) + 1))
                            .divide(BigDecimal.valueOf(periodCalendar), SCALE, RoundingMode.HALF_UP);
            Map<String, BigDecimal> att = new LinkedHashMap<>();
            Map<String, BigDecimal> nightAfterDay = new LinkedHashMap<>();
            for (AttendanceLine l : attendance) {
                BigDecimal q = overlap(l, from, to);
                if (q.signum() != 0) {
                    att.merge(l.category(), q, BigDecimal::add);
                    if (l.precededByDayOt()) {
                        nightAfterDay.merge(l.category(), q, BigDecimal::add);
                    }
                }
            }
            BigDecimal worked;
            BigDecimal leave = BigDecimal.ZERO;
            BigDecimal unpaid = BigDecimal.ZERO;
            BigDecimal siLeave = BigDecimal.ZERO;
            if (timesheet) {
                worked = sum(att, "WORKED_DAYS");
                leave = sumPrefix(att, "PAID_LEAVE_DAYS.").add(sum(att, "HOLIDAY_DAYS"));
                unpaid = sumPrefix(att, "UNPAID_DAYS.");
                siLeave = sumPrefix(att, "SI_LEAVE_DAYS.");
            } else {
                worked = std;
            }
            out.add(new Slice(from, to, salary, std, worked, leave, unpaid, siLeave, att, nightAfterDay,
                    List.copyOf(starts.get(from))));
        }
        return out;
    }

    private static void mark(TreeMap<LocalDate, List<String>> starts, LocalDate d, LocalDate first, LocalDate last,
            String reason) {
        if (d.isAfter(first) && !d.isAfter(last)) {
            List<String> reasons = starts.computeIfAbsent(d, x -> new ArrayList<>());
            if (!reasons.contains(reason)) {
                reasons.add(reason);
            }
        }
    }

    static long workingDays(Period p, LocalDate from, LocalDate to) {
        long n = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (p.workingDay() == null || p.workingDay().test(d)) {
                n++;
            }
        }
        return n;
    }

    /** The part of a T&amp;A line inside {@code [from, to]}, by calendar days. */
    private static BigDecimal overlap(AttendanceLine l, LocalDate from, LocalDate to) {
        LocalDate a = l.from().isAfter(from) ? l.from() : from;
        LocalDate b = l.to().isBefore(to) ? l.to() : to;
        if (a.isAfter(b)) {
            return BigDecimal.ZERO;
        }
        long lineDays = ChronoUnit.DAYS.between(l.from(), l.to()) + 1;
        long inside = ChronoUnit.DAYS.between(a, b) + 1;
        if (inside == lineDays) {
            return l.quantity();
        }
        return l.quantity().multiply(BigDecimal.valueOf(inside))
                .divide(BigDecimal.valueOf(lineDays), SCALE, RoundingMode.HALF_UP);
    }

    static BigDecimal sum(Map<String, BigDecimal> att, String category) {
        return att.getOrDefault(category, BigDecimal.ZERO);
    }

    static BigDecimal sumPrefix(Map<String, BigDecimal> att, String prefix) {
        return att.entrySet().stream().filter(e -> e.getKey().startsWith(prefix)).map(Map.Entry::getValue)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
