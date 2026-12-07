package vn.yourhrm.payroll.internal.domain.pit;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * The 183-day residency test (BR-PAY-065, US-PAY-077; Luật Thuế TNCN, TT 111/2013 Art. 1.1.a {@code [verify-legal]}).
 * A person is resident for a tax year when present in Vietnam at least {@code minDays} days in the calendar year, or,
 * in the year of the first arrival, in the 12 consecutive months from that arrival. The arrival day and the departure
 * day of one stay count as a single day. Stays not ended by {@code asOf} are counted up to {@code asOf}. Other bases
 * (permanent residence, a lease of 183 days or more) are not visible in the data: People decides on them.
 */
public final class ResidencyDays {

    public static final String RESIDENT = "RESIDENT";
    public static final String NON_RESIDENT = "NON_RESIDENT";

    /** One stay: {@code exit} is the inclusive last day, null while still in Vietnam. */
    public record Stay(LocalDate entry, LocalDate exit) {
    }

    /**
     * @param windowStart  first arrival, when it falls in the tax year (the 12-month test applies); else null
     * @param daysInWindow days in the 12 months from {@code windowStart}, null when the test does not apply
     * @param basis        DAYS_183 (calendar year), MONTHS_12 (window) or NOT_MET
     */
    public record Result(int daysInCalendarYear, LocalDate windowStart, Integer daysInWindow, String residency,
            String basis) {
    }

    private ResidencyDays() {
    }

    public static Result check(List<Stay> stays, int taxYear, LocalDate asOf, int minDays) {
        LocalDate ys = LocalDate.of(taxYear, 1, 1);
        LocalDate ye = LocalDate.of(taxYear, 12, 31);
        int year = days(stays, ys, ye, asOf);
        LocalDate first = stays.stream().map(Stay::entry).min(LocalDate::compareTo).orElse(null);
        LocalDate windowStart = first != null && first.getYear() == taxYear ? first : null;
        Integer window = windowStart == null ? null
                : days(stays, windowStart, windowStart.plusMonths(12).minusDays(1), asOf);
        if (year >= minDays) {
            return new Result(year, windowStart, window, RESIDENT, "DAYS_183");
        }
        if (window != null && window >= minDays) {
            return new Result(year, windowStart, window, RESIDENT, "MONTHS_12");
        }
        return new Result(year, windowStart, window, NON_RESIDENT, "NOT_MET");
    }

    /** Days present in {@code [from, to]} (inclusive), counted up to {@code asOf}. */
    public static int days(List<Stay> stays, LocalDate from, LocalDate to, LocalDate asOf) {
        LocalDate end = to.isAfter(asOf) ? asOf : to;
        int total = 0;
        for (Stay s : stays) {
            LocalDate a = s.entry().isBefore(from) ? from : s.entry();
            LocalDate stayEnd = s.exit() == null || s.exit().isAfter(asOf) ? asOf : s.exit();
            LocalDate b = stayEnd.isAfter(end) ? end : stayEnd;
            if (b.isBefore(a)) {
                continue;
            }
            long n = ChronoUnit.DAYS.between(a, b) + 1;
            boolean wholeStay = !s.entry().isBefore(from) && s.exit() != null && !s.exit().isAfter(end);
            if (wholeStay && s.exit().isAfter(s.entry())) {
                n--; // arrival and departure day are one day
            }
            total += (int) n;
        }
        return total;
    }
}
