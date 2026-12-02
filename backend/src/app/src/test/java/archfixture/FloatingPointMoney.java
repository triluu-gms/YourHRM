package archfixture;

import java.math.BigDecimal;

/**
 * Deliberately broken payroll-style class used by ArchitectureTest to prove that the NFR-PAY-002 / US-PAY-002 rule
 * (no {@code float} / {@code double} in payroll code) detects floating-point arithmetic.
 */
public class FloatingPointMoney {

    public BigDecimal exact(BigDecimal amount) {
        return amount;
    }

    public double approximate(BigDecimal amount) {
        return amount.doubleValue() * 1.5;
    }
}
