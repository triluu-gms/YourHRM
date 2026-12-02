package vn.yourhrm.payroll.api;

import java.time.LocalDate;

/**
 * Daily reminders of the pay calendar (US-PAY-019), run by the platform job scheduler once per tenant inside that
 * tenant's {@code TenantContext}. Idempotent and re-runnable on the same day (Core de-duplicates per recipient and
 * key). Until the scheduler exists, {@code POST /api/v1/payroll/reminders/run} runs it. T&amp;A reminds its own
 * administrators of the close deadline published in the calendar.
 */
public interface PayrollReminderJobs {

    /**
     * @param approvalDue periods whose payroll administrators were reminded of the approval deadline
     * @param failures    notifications that could not be sent (logged; never stop the run)
     */
    record Summary(LocalDate day, int approvalDue, int failures) {
    }

    Summary runDaily(LocalDate today);
}
