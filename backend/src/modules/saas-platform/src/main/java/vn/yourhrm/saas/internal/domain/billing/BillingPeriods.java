package vn.yourhrm.saas.internal.domain.billing;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Billing periods and day-based proration (BR-SAAS-011, BR-SAAS-012). Periods are calendar-aligned: MONTHLY = the
 * calendar month, QUARTERLY = the calendar quarter, ANNUAL = the calendar year [PO-confirm D-dev1-04]. A fee is billed
 * per month (BR-SAAS-012: a quarter or a year is the sum of its months); an item active for part of a month pays
 * {@code activeDays / daysInMonth} of the month.
 */
public final class BillingPeriods {

    /** A period, both ends inclusive. */
    public record Period(LocalDate start, LocalDate end) {

        public Period {
            if (end.isBefore(start)) {
                throw new IllegalArgumentException("A period ends before it starts");
            }
        }

        public long days() {
            return ChronoUnit.DAYS.between(start, end) + 1;
        }

        public boolean contains(LocalDate d) {
            return !d.isBefore(start) && !d.isAfter(end);
        }

        public List<YearMonth> months() {
            List<YearMonth> out = new ArrayList<>();
            for (YearMonth m = YearMonth.from(start); !m.isAfter(YearMonth.from(end)); m = m.plusMonths(1)) {
                out.add(m);
            }
            return out;
        }
    }

    private static final MathContext MC = MathContext.DECIMAL64;

    private BillingPeriods() {
    }

    /** The billing period of {@code cycle} that contains {@code day}. */
    public static Period period(String cycle, LocalDate day) {
        return switch (cycle == null ? "MONTHLY" : cycle) {
            case "MONTHLY" -> new Period(day.withDayOfMonth(1), YearMonth.from(day).atEndOfMonth());
            case "QUARTERLY" -> {
                int firstMonth = ((day.getMonthValue() - 1) / 3) * 3 + 1;
                LocalDate s = LocalDate.of(day.getYear(), firstMonth, 1);
                yield new Period(s, s.plusMonths(3).minusDays(1));
            }
            case "ANNUAL" -> new Period(LocalDate.of(day.getYear(), 1, 1), LocalDate.of(day.getYear(), 12, 31));
            default -> throw new IllegalArgumentException("Unknown billing cycle " + cycle);
        };
    }

    /** The first day of the period after the one containing {@code day}. */
    public static LocalDate nextPeriodStart(String cycle, LocalDate day) {
        return period(cycle, day).end().plusDays(1);
    }

    /**
     * Days of {@code month} on which something running {@code from}..{@code to} (inclusive, {@code to} null = open)
     * was active.
     */
    public static long activeDays(LocalDate from, LocalDate to, YearMonth month) {
        LocalDate s = month.atDay(1);
        LocalDate e = month.atEndOfMonth();
        LocalDate a = from.isAfter(s) ? from : s;
        LocalDate b = to == null || to.isAfter(e) ? e : to;
        return b.isBefore(a) ? 0 : ChronoUnit.DAYS.between(a, b) + 1;
    }

    /** Share of {@code month} covered by {@code activeDays}: 1 for a full month. */
    public static BigDecimal monthFraction(long activeDays, YearMonth month) {
        return BigDecimal.valueOf(activeDays).divide(BigDecimal.valueOf(month.lengthOfMonth()), MC);
    }

    /** Share of {@code period} that remains from {@code day} (inclusive) to its end. */
    public static BigDecimal remainingFraction(Period period, LocalDate day) {
        if (!period.contains(day)) {
            return day.isBefore(period.start()) ? BigDecimal.ONE : BigDecimal.ZERO;
        }
        long remaining = ChronoUnit.DAYS.between(day, period.end()) + 1;
        return BigDecimal.valueOf(remaining).divide(BigDecimal.valueOf(period.days()), MC);
    }

    /** Number of months of a period of {@code cycle}. */
    public static int monthsPerPeriod(String cycle) {
        return switch (cycle) {
            case "MONTHLY" -> 1;
            case "QUARTERLY" -> 3;
            case "ANNUAL" -> 12;
            default -> throw new IllegalArgumentException("Unknown billing cycle " + cycle);
        };
    }
}
