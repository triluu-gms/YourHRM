package vn.yourhrm.payroll.internal.domain.pit;

import java.math.BigDecimal;

/**
 * The PIT split of one component amount in one pay month (BR-PAY-003): {@code exempt + taxable = amount}, both
 * &gt;= 0.
 *
 * @param amount             the component amount split
 * @param exempt             the PIT-exempt part
 * @param taxable            the part added to taxable income
 * @param capRemainingBefore amount cap only: what was left of the cap in its period before this amount
 *                           ({@code max(0, cap - usedInPeriod)}); null otherwise
 * @param usedInPeriodAfter  amount cap only: exempt used in the cap period including this amount (the value to carry
 *                           to the next run of the month / year, e.g. a YTD balance); null otherwise
 * @param taxableLimit       housing rule only: the maximum taxable part (pct x other taxable income); null otherwise
 */
public record PitSplit(BigDecimal amount, BigDecimal exempt, BigDecimal taxable, BigDecimal capRemainingBefore,
        BigDecimal usedInPeriodAfter, BigDecimal taxableLimit) {
}
