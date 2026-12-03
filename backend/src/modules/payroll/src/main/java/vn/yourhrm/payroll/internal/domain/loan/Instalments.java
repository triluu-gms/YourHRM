package vn.yourhrm.payroll.internal.domain.loan;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * The instalment plan of an interest-free loan or advance (BR-PAY-091, US-PAY-089; interest is P2): whole VND, equal
 * instalments with the rounding remainder on the last one, so the instalments always add up to the amount.
 */
public final class Instalments {

    /** The longest plan accepted (10 years of monthly instalments). */
    public static final int MAX_COUNT = 120;

    private Instalments() {
    }

    /** {@code count} equal instalments of {@code amount}; the last takes the remainder. */
    public static List<BigDecimal> byCount(BigDecimal amount, int count) {
        if (count < 1 || count > MAX_COUNT) {
            throw new IllegalArgumentException("count");
        }
        BigDecimal each = amount.divide(BigDecimal.valueOf(count), 0, RoundingMode.DOWN);
        List<BigDecimal> out = new ArrayList<>();
        for (int i = 1; i < count; i++) {
            out.add(each);
        }
        out.add(amount.subtract(each.multiply(BigDecimal.valueOf(count - 1L))));
        return out;
    }

    /** Instalments of {@code instalment} until {@code amount} is covered; the last one is what is left. */
    public static List<BigDecimal> byAmount(BigDecimal amount, BigDecimal instalment) {
        if (instalment.signum() <= 0) {
            throw new IllegalArgumentException("instalment");
        }
        int count = amount.divide(instalment, 0, RoundingMode.CEILING).intValueExact();
        if (count < 1 || count > MAX_COUNT) {
            throw new IllegalArgumentException("count");
        }
        List<BigDecimal> out = new ArrayList<>();
        BigDecimal left = amount;
        while (left.signum() > 0) {
            BigDecimal x = left.min(instalment);
            out.add(x);
            left = left.subtract(x);
        }
        return out;
    }
}
