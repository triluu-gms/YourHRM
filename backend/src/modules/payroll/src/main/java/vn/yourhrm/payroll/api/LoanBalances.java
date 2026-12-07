package vn.yourhrm.payroll.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Read API of the outstanding loans and advances of an employment (IF-PAY-P-09, US-PAY-090; Payroll owns loans, gap §5
 * #21b): People's offboarding checklist shows what the employee still owes; the balance still open on the last day
 * is recovered in the final pay. Evaluated in the current {@code TenantContext} without a user permission check
 * (system-to-system); callers show the amounts under their own compensation permission.
 */
public interface LoanBalances {

    /**
     * One loan or advance still open.
     *
     * @param loanType       LOAN, SALARY_ADVANCE or CASH_ADVANCE
     * @param status         ACTIVE, PAUSED or PENDING_APPROVAL (not yet disbursed: not in the total)
     * @param nextDueMonth   month of the next open instalment, null when none is scheduled
     * @param nextInstalment what is open on that instalment
     */
    record Balance(UUID loanId, String loanNo, String loanType, String status, BigDecimal principal,
            BigDecimal outstanding, LocalDate nextDueMonth, BigDecimal nextInstalment) {
    }

    /** @param totalOutstanding Σ outstanding of the ACTIVE and PAUSED loans */
    record Summary(UUID employmentId, BigDecimal totalOutstanding, List<Balance> loans) {
    }

    Summary outstanding(UUID employmentId);
}
