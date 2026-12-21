package vn.yourhrm.recruitment.internal.plan;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Budget cost arithmetic of a plan line (BR-REC-003): monthly cost = reference salary × FTE × (1 + on-cost rate),
 * rounded to whole VND (half up); period cost = monthly cost × months of the plan period. A started month counts as a
 * month (plan periods are normally whole months). BigDecimal only.
 */
public final class PlanCost {

    private PlanCost() {
    }

    public static BigDecimal monthly(BigDecimal referenceSalary, BigDecimal fte, BigDecimal onCostRate) {
        BigDecimal rate = onCostRate == null ? BigDecimal.ZERO : onCostRate;
        return referenceSalary.multiply(fte).multiply(BigDecimal.ONE.add(rate)).setScale(0, RoundingMode.HALF_UP);
    }

    /** Calendar months touched by [start, end] (end inclusive). */
    public static int months(LocalDate start, LocalDate end) {
        return (int) ChronoUnit.MONTHS.between(start.withDayOfMonth(1), end.withDayOfMonth(1)) + 1;
    }

    public static BigDecimal period(BigDecimal monthly, LocalDate start, LocalDate end) {
        return monthly.multiply(BigDecimal.valueOf(months(start, end)));
    }
}
