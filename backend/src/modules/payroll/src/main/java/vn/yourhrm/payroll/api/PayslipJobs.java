package vn.yourhrm.payroll.api;

import java.time.Instant;

/**
 * Publication of payslips (US-PAY-094/096, BR-PAY-101/102), run by the platform job scheduler (e.g. every 15 minutes)
 * once per tenant inside that tenant's {@code TenantContext}. Idempotent and re-runnable: issues the payslips of
 * approved runs that have none yet, publishes every PENDING payslip whose publication time has come (the run still
 * approved), notifies the employee in-app and by e-mail, and marks for printing the employees no one can notify. Until
 * the scheduler exists, {@code POST /api/v1/payroll/payslips/publish-due} runs it.
 */
public interface PayslipJobs {

    /**
     * @param issuedRuns runs whose payslips were issued by this run of the job
     * @param published  payslips published
     * @param needsPrint published payslips of employees without a user to notify (to print, R3-05)
     * @param failures   payslips that could not be published or notified (logged; retried next time)
     */
    record Summary(Instant at, int issuedRuns, int published, int needsPrint, int failures) {
    }

    Summary publishDue(Instant now);
}
