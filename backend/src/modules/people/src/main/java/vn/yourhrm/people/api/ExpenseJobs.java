package vn.yourhrm.people.api;

import java.time.LocalDate;

/**
 * Daily work of the expense stream (Dev4 ppl-p2), run by People's daily job per tenant: overdue cash advances with the
 * employee's consent are sent to payroll as a deduction ({@code people.AdvanceDeductionRequested}). Idempotent.
 */
public interface ExpenseJobs {

    /** @return the number of advances sent to payroll */
    int requestOverdueDeductionsDue(LocalDate today);
}
