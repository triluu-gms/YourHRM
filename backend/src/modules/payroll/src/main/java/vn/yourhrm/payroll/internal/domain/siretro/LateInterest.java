package vn.yourhrm.payroll.internal.domain.siretro;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Late-payment interest of a retroactive SI adjustment (BR-PAY-048; Luật BHXH 2024, {@code [verify-legal]}): the
 * contribution of a month is due by the last day of the month {@code dueMonthsAfter} months after it; an amount paid
 * later bears {@code dailyRate} (a fraction, e.g. 0.0003 = 0.03%/day) per day from the day after the due date up to
 * {@code asOf}. Only an underpayment (a positive delta) bears interest. Rounded to the đồng, half up. Pure.
 */
public final class LateInterest {

    /** {@code amount} is null when the daily rate is unknown (legal value missing). */
    public record Result(LocalDate dueDate, int lateDays, BigDecimal amount) {
    }

    private LateInterest() {
    }

    /** The last day of the month {@code dueMonthsAfter} months after {@code originMonth}. */
    public static LocalDate dueDate(LocalDate originMonth, int dueMonthsAfter) {
        if (dueMonthsAfter < 0) {
            throw new IllegalArgumentException("dueMonthsAfter must be 0 or more");
        }
        return originMonth.withDayOfMonth(1).plusMonths(dueMonthsAfter + 1L).minusDays(1);
    }

    public static Result compute(LocalDate originMonth, BigDecimal delta, BigDecimal dailyRate, int dueMonthsAfter,
            LocalDate asOf) {
        LocalDate due = dueDate(originMonth, dueMonthsAfter);
        int days = asOf.isAfter(due) ? (int) ChronoUnit.DAYS.between(due, asOf) : 0;
        if (dailyRate == null) {
            return new Result(due, days, null);
        }
        if (delta == null || delta.signum() <= 0 || days == 0) {
            return new Result(due, days, BigDecimal.ZERO);
        }
        BigDecimal amount = delta.multiply(dailyRate).multiply(BigDecimal.valueOf(days))
                .setScale(0, RoundingMode.HALF_UP);
        return new Result(due, days, amount);
    }
}
