package vn.yourhrm.payroll.internal.domain.pit;

import java.math.BigDecimal;
import java.util.Map;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.AmountCap;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.FullyExempt;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.FullyTaxable;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.TaxableShareOfOtherIncome;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Builds the {@link PitExemption} of a component version from its BR-PAY-002 PIT flags and the legal value read for
 * its cap key (BR-PAY-003, US-PAY-012). Pure; every refusal is a 422 problem.
 *
 * <ul>
 * <li><b>Cap key and cap amount both set:</b> the effective cap is the <em>lower</em> of the two. A company policy may
 * exempt less than the law allows, never more; above the legal ceiling the excess stays taxable.
 * <li><b>Only a key:</b> the legal value. <b>Only an amount:</b> the company-policy amount (phone, fuel, travel).
 * <li><b>Housing</b> (cap key in {@link PitCapKeys#TAXABLE_SHARE_KEYS}): the legal value is a percentage; it takes no
 * company amount ({@code pit-cap-amount-not-applicable}) and only the MONTH period
 * ({@code pit-cap-period-not-applicable}) - the share is of the month's other taxable income.
 * <li>A legal cap amount is a number &gt;= 0 with at most 4 decimals; a percentage lies in [0, 100]. Anything else in
 * LPS is refused as {@code legal-parameter-invalid} (fail closed, never a fallback).
 * </ul>
 */
public final class PitExemptions {

    public static final BigDecimal HUNDRED = new BigDecimal("100");

    private PitExemptions() {
    }

    /**
     * @param treatment  the version's PIT treatment
     * @param capKey     the version's {@code pit_cap_param_key} (may be null)
     * @param legalValue the LPS value of {@code capKey} as of the period date; required when {@code capKey} is set
     * @param companyCap the version's {@code pit_cap_amount} (may be null)
     * @param period     the version's {@code pit_cap_period}
     */
    public static PitExemption of(PitTreatment treatment, String capKey, BigDecimal legalValue, BigDecimal companyCap,
            PitCapPeriod period) {
        switch (treatment) {
            case TAXABLE:
                return new FullyTaxable();
            case EXEMPT:
                return new FullyExempt();
            default:
                break;
        }
        if (capKey != null && legalValue == null) {
            throw new IllegalArgumentException("The legal value of " + capKey + " must be resolved first");
        }
        if (PitCapKeys.isTaxableShareKey(capKey)) {
            if (companyCap != null) {
                throw ApiException.unprocessable("pit-cap-amount-not-applicable", "The housing rule (" + capKey
                        + ") limits the taxable part to a share of the other taxable income; it takes no company cap"
                        + " amount");
            }
            if (period != PitCapPeriod.MONTH) {
                throw ApiException.unprocessable("pit-cap-period-not-applicable", "The housing rule (" + capKey
                        + ") applies to the month's taxable income: its cap period is MONTH");
            }
            return new TaxableShareOfOtherIncome(percentage(capKey, legalValue));
        }
        if (capKey == null && companyCap == null) {
            throw ApiException.unprocessable("pit-cap-required", "A PARTIAL_EXEMPT component needs a cap: a legal"
                    + " parameter key or a company-policy amount");
        }
        if (period == null) {
            throw ApiException.unprocessable("pit-cap-period-required",
                    "A PARTIAL_EXEMPT component needs the period of its cap (MONTH or YEAR)");
        }
        BigDecimal legal = capKey == null ? null : legalAmount(capKey, legalValue);
        if (companyCap != null && companyCap.signum() <= 0) {
            throw ApiException.unprocessable("invalid-pit-cap-amount", "The PIT cap amount is positive");
        }
        BigDecimal cap = legal == null ? companyCap : companyCap == null ? legal : legal.min(companyCap);
        return new AmountCap(PitSplitter.normalise(cap), period);
    }

    private static BigDecimal legalAmount(String key, BigDecimal v) {
        BigDecimal a = v.stripTrailingZeros();
        if (a.signum() < 0 || a.scale() > PitSplitter.SCALE) {
            throw invalidLegal(key, v, "an amount >= 0 with at most " + PitSplitter.SCALE + " decimals");
        }
        return a;
    }

    private static BigDecimal percentage(String key, BigDecimal v) {
        if (v.signum() < 0 || v.compareTo(HUNDRED) > 0) {
            throw invalidLegal(key, v, "a percentage between 0 and 100");
        }
        return v.stripTrailingZeros();
    }

    /** 422 {@code legal-parameter-invalid}: the published value cannot be used (fail closed). */
    public static ApiException invalidLegal(String key, Object value, String expected) {
        return ApiException.unprocessable("legal-parameter-invalid", "Legal parameter " + key + " has the value "
                + value + "; expected " + expected, Map.of("key", key));
    }
}
