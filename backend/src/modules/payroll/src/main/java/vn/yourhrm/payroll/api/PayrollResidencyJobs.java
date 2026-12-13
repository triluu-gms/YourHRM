package vn.yourhrm.payroll.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Monthly 183-day residency check (BR-PAY-065, US-PAY-077), run by the platform job scheduler once per tenant inside
 * that tenant's {@code TenantContext}, for every legal entity and the tax year of {@code asOf}. Re-runnable: open rows
 * are recomputed, rows already sent to People or dismissed are kept. Until the scheduler exists Payroll's own
 * {@code PayrollJobScheduling} runs it monthly; C&amp;B can also run it per legal entity through
 * {@code POST /api/v1/payroll/pit/residency-checks/run}.
 */
public interface PayrollResidencyJobs {

    /**
     * @param checked employments checked
     * @param flagged checks whose computed status differs from People's (OPEN)
     * @param failedLegalEntities legal entities whose check failed (logged; the others still ran)
     */
    record Summary(LocalDate asOf, int legalEntities, int checked, int flagged, List<UUID> failedLegalEntities) {
    }

    Summary runMonthly(LocalDate asOf);
}
