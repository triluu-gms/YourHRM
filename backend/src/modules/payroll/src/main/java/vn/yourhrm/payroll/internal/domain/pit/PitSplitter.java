package vn.yourhrm.payroll.internal.domain.pit;

import java.math.BigDecimal;
import java.math.RoundingMode;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.AmountCap;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.FullyExempt;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.FullyTaxable;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.TaxableShareOfOtherIncome;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Splits one component amount of one pay month into its PIT-exempt and taxable parts (BR-PAY-003, US-PAY-012).
 * Deterministic kernel code: BigDecimal only, no clock, no I/O, explicit rounding.
 *
 * <p><b>Algorithm</b> ({@code exempt + taxable = amount} always):
 * <ul>
 * <li>TAXABLE: taxable = amount. EXEMPT: exempt = amount.
 * <li>Amount cap (MONTH or YEAR): {@code remaining = max(0, cap - usedInPeriod)}, {@code exempt = min(amount,
 * remaining)}, taxable = the rest. {@code usedInPeriod} is the exempt part of this component already used in the cap
 * period: for YEAR the year to date of the tax year (uniform), for MONTH the earlier runs of the same month
 * (BR-PAY-052, several runs a month; 0 for the first). A cap lowered mid-year applies to the whole year to date: when
 * more than the new cap was used, nothing is left (never a negative exemption).
 * <li>Housing: {@code taxableLimit = otherTaxableIncome x pct / 100}, rounded HALF_UP to 4 decimals (the
 * {@code numeric(19,4)} money scale); {@code taxable = min(amount, taxableLimit)}, exempt = the rest.
 * {@code otherTaxableIncome} is the month's taxable income from every other component, after their own splits
 * (taxable parts only, housing excluded): the run computes housing last. With several runs a month the caller passes
 * month-cumulative housing and other income and deducts what earlier runs already declared taxable.
 * </ul>
 * <p><b>Rounding:</b> the amount cap split is exact (min / subtract of 4-decimal amounts); only the housing percentage
 * is rounded, as above. Component rounding (BR-PAY-012) is applied to the amount before the split.
 *
 * <p><b>Refused (422):</b> a negative or over-precise amount ({@code invalid-pit-split-amount}), a negative
 * {@code usedInPeriod} ({@code invalid-pit-cap-used}), a missing or negative other taxable income for housing
 * ({@code other-taxable-income-required} / {@code invalid-other-taxable-income}). Negative amounts are refused rather
 * than "un-split": retro pay recalculates the origin period as known now (BR-PAY-076), so a reversal is a new split of
 * the corrected amount, not a negative one. A zero amount splits into 0 / 0. {@code usedInPeriod} is ignored by the
 * TAXABLE / EXEMPT / housing rules.
 */
public final class PitSplitter {

    /** Money scale of {@code numeric(19,4)}. */
    public static final int SCALE = 4;

    private PitSplitter() {
    }

    /**
     * @param rule               the resolved exemption of the component version in force
     * @param amount             the component amount of the month (&gt;= 0, at most 4 decimals)
     * @param usedInPeriod       amount cap only: exempt already used in the cap period; null means 0
     * @param otherTaxableIncome housing only: the month's other taxable income; ignored otherwise
     */
    public static PitSplit split(PitExemption rule, BigDecimal amount, BigDecimal usedInPeriod,
            BigDecimal otherTaxableIncome) {
        BigDecimal a = money(amount, "invalid-pit-split-amount", "The amount to split");
        return switch (rule) {
            case FullyTaxable t -> new PitSplit(a, zero(), a, null, null, null);
            case FullyExempt e -> new PitSplit(a, a, zero(), null, null, null);
            case AmountCap c -> capped(a, c, usedInPeriod == null ? zero()
                    : money(usedInPeriod, "invalid-pit-cap-used", "The exempt amount already used in the cap period"));
            case TaxableShareOfOtherIncome h -> housing(a, h, otherTaxableIncome);
        };
    }

    private static PitSplit capped(BigDecimal amount, AmountCap c, BigDecimal used) {
        BigDecimal remaining = normalise(c.cap().subtract(used).max(BigDecimal.ZERO));
        BigDecimal exempt = normalise(amount.min(remaining));
        BigDecimal taxable = normalise(amount.subtract(exempt));
        return new PitSplit(amount, exempt, taxable, remaining, normalise(used.add(exempt)), null);
    }

    private static PitSplit housing(BigDecimal amount, TaxableShareOfOtherIncome h, BigDecimal other) {
        if (other == null) {
            throw ApiException.unprocessable("other-taxable-income-required", "The housing rule needs the month's"
                    + " other taxable income (otherTaxableIncome)");
        }
        BigDecimal o = money(other, "invalid-other-taxable-income", "The other taxable income");
        BigDecimal limit = normalise(o.multiply(h.maxTaxablePct()).divide(PitExemptions.HUNDRED, SCALE,
                RoundingMode.HALF_UP));
        BigDecimal taxable = normalise(amount.min(limit));
        return new PitSplit(amount, normalise(amount.subtract(taxable)), taxable, null, null, limit);
    }

    private static BigDecimal money(BigDecimal v, String code, String what) {
        if (v == null) {
            throw ApiException.unprocessable(code, what + " is required");
        }
        BigDecimal n = v.stripTrailingZeros();
        if (n.signum() < 0) {
            throw ApiException.unprocessable(code, what + " cannot be negative");
        }
        if (n.scale() > SCALE || n.precision() - n.scale() > 15) {
            throw ApiException.unprocessable(code, what + " has at most 15 integer digits and " + SCALE
                    + " decimals");
        }
        return normalise(n);
    }

    /** Trailing zeros stripped, never an exponent (730000, not 7.3E+5). */
    static BigDecimal normalise(BigDecimal v) {
        BigDecimal n = v.stripTrailingZeros();
        return n.scale() < 0 ? n.setScale(0) : n;
    }

    private static BigDecimal zero() {
        return BigDecimal.ZERO;
    }
}
