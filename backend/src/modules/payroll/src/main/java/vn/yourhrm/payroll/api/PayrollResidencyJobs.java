package vn.yourhrm.payroll.api;

import java.time.LocalDate;

/**
 * Monthly 183-day residency check (BR-PAY-065, US-PAY-077), run by the platform job scheduler once per tenant inside
 * that tenant's {@code TenantContext}, for every legal entity and the tax year of {@code asOf}. Re-runnable: open rows
 * are recomputed, rows already sent to People or dismissed are kept. Until the scheduler exists, C&amp;B runs it per
 * legal entity through {@code POST /api/v1/payroll/pit/residency-checks/run}.
 */
public interface PayrollResidencyJobs {

    /**
     * @param checked employments checked
     * @param flagged checks whose computed status differs from People's (OPEN)
     */
    record Summary(LocalDate asOf, int legalEntities, int checked, int flagged) {
    }

    Summary runMonthly(LocalDate asOf);
}
