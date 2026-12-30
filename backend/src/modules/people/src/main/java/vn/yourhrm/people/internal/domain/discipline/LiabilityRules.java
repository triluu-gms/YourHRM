package vn.yourhrm.people.internal.domain.discipline;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Material liability plan (BR-PPL-083, Labour Code art. 102 / 129 [verify-legal]): the compensation never exceeds the
 * damage; it is recovered by equal monthly deductions, the last one taking the remainder. The monthly deduction is
 * compared with the legal cap ({@link #CAP_KEY}, 30 % of the monthly pay in the BRD example) of the current salary:
 * above it is a WARNING here, Payroll enforces the cap on the real net pay (BR-PAY-092).
 */
public final class LiabilityRules {

    /** Shared with Payroll's deduction orders. */
    public static final String CAP_KEY = "DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT";

    public record Instalment(int seq, LocalDate payMonth, BigDecimal amount) {
    }

    private LiabilityRules() {
    }

    public static List<Instalment> plan(BigDecimal compensation, BigDecimal monthly, LocalDate firstPayMonth) {
        if (compensation.signum() <= 0 || monthly.signum() <= 0) {
            throw new IllegalArgumentException("Amounts must be positive");
        }
        if (monthly.compareTo(compensation) > 0) {
            throw new IllegalArgumentException("The monthly deduction cannot exceed the compensation");
        }
        int count = compensation.divide(monthly, 0, RoundingMode.CEILING).intValueExact();
        if (count > 600) {
            throw new IllegalArgumentException("The plan would last more than 600 months");
        }
        LocalDate month = firstPayMonth.withDayOfMonth(1);
        List<Instalment> out = new ArrayList<>();
        BigDecimal left = compensation;
        for (int i = 1; i <= count; i++) {
            BigDecimal amount = i == count ? left : monthly;
            out.add(new Instalment(i, month.plusMonths(i - 1L), amount));
            left = left.subtract(amount);
        }
        return out;
    }

    /** Monthly cap amount: {@code salary × pct / 100}, rounded down to the unit. */
    public static BigDecimal cap(BigDecimal monthlySalary, BigDecimal pct) {
        return monthlySalary.multiply(pct).divide(BigDecimal.valueOf(100), 0, RoundingMode.DOWN);
    }
}
