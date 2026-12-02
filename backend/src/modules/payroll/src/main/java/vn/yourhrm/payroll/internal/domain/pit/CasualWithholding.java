package vn.yourhrm.payroll.internal.domain.pit;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Withholding on a casual payment (BR-PAY-054/055, US-PAY-075): service contracts, labour contracts under 3 months and
 * other non-employees. Non-residents: the non-resident rate on every payment. Residents: nothing under the threshold
 * per payment, nothing with a valid 08/CK-TNCN commitment of the tax year that is not exceeded, else the casual rate.
 * Rates are percent values from the legal pack ({@code [verify-legal]}); the PIT is rounded to the dong.
 */
public final class CasualWithholding {

    /** The decision: method of {@code pay.casual_payment.withholding_method}, the rate as a fraction and the PIT. */
    public record Decision(String method, BigDecimal rate, BigDecimal pit) {

        public BigDecimal net(BigDecimal gross) {
            return gross.subtract(pit);
        }
    }

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private CasualWithholding() {
    }

    /**
     * @param residentRatePct    casual rate (PIT.CASUAL.RATE)
     * @param nonResidentRatePct non-resident rate (PIT.NON_RESIDENT_RATE)
     * @param threshold          payment from which residents are withheld (PIT.CASUAL.THRESHOLD)
     * @param commitment         a valid, not exceeded 08/CK-TNCN of the tax year is on file
     */
    public static Decision decide(BigDecimal gross, boolean nonResident, boolean commitment,
            BigDecimal residentRatePct, BigDecimal nonResidentRatePct, BigDecimal threshold) {
        if (gross.signum() <= 0) {
            throw new IllegalArgumentException("A casual payment is positive");
        }
        if (nonResident) {
            return flat("FLAT_20", gross, nonResidentRatePct);
        }
        if (gross.compareTo(threshold) < 0) {
            return new Decision("NONE_BELOW_THRESHOLD", BigDecimal.ZERO, BigDecimal.ZERO);
        }
        if (commitment) {
            return new Decision("NONE_COMMITMENT", BigDecimal.ZERO, BigDecimal.ZERO);
        }
        return flat("FLAT_10", gross, residentRatePct);
    }

    private static Decision flat(String method, BigDecimal gross, BigDecimal ratePct) {
        return new Decision(method, ratePct.divide(HUNDRED, 8, RoundingMode.HALF_UP),
                gross.multiply(ratePct).divide(HUNDRED, 0, RoundingMode.HALF_UP));
    }
}
