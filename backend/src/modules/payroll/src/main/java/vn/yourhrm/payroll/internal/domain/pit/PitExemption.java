package vn.yourhrm.payroll.internal.domain.pit;

import java.math.BigDecimal;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;

/**
 * How one component's amount splits into a PIT-exempt and a taxable part (BR-PAY-002/003, US-PAY-012), with every
 * cap already resolved to a number for the period date (legal values come from LPS through the application layer,
 * never from code). Built by {@link PitExemptions}; applied by {@link PitSplitter}.
 */
public sealed interface PitExemption {

    /** TAXABLE: the whole amount is taxable. */
    record FullyTaxable() implements PitExemption {
    }

    /** EXEMPT: the whole amount is exempt. */
    record FullyExempt() implements PitExemption {
    }

    /**
     * PARTIAL_EXEMPT with an amount cap: exempt up to {@code cap} per {@code period} (MONTH: meal, phone, fuel,
     * travel; YEAR: uniform, tracked year to date); the excess is taxable.
     *
     * @param cap    the effective cap (&gt;= 0, at most 4 decimals): the lower of the legal cap and the company-policy
     *               cap when both are set
     * @param period the period the cap applies to
     */
    record AmountCap(BigDecimal cap, PitCapPeriod period) implements PitExemption {
    }

    /**
     * PARTIAL_EXEMPT housing rule: the taxable part is at most {@code maxTaxablePct} percent of the other taxable
     * income of the month (housing excluded); the rest of the housing amount is exempt.
     *
     * @param maxTaxablePct a percentage, 0 &lt;= pct &lt;= 100 (example 15 {@code [verify-legal]})
     */
    record TaxableShareOfOtherIncome(BigDecimal maxTaxablePct) implements PitExemption {
    }
}
