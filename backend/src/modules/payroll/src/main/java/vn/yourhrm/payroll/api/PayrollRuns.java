package vn.yourhrm.payroll.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read access to payroll runs for other modules and the later payroll stories (bank file, payslips, GL export,
 * reports): the run header and its status, never amounts (those stay behind Payroll's own permissions). Evaluated for
 * the current tenant; no permission check (the caller owns its authorisation).
 */
public interface PayrollRuns {

    /**
     * @param status DRAFT, CALCULATED, SUBMITTED, APPROVED, PAID, CLOSED, REJECTED, UNLOCKED, REVERSED or CANCELLED
     */
    record RunInfo(UUID id, String runNo, UUID legalEntityId, UUID payGroupId, UUID payPeriodId,
            LocalDate periodMonth, LocalDate taxMonth, String runType, String subtypeCode, String status,
            Integer headcount, Instant approvedAt, Instant paidAt) {
    }

    Optional<RunInfo> run(UUID runId);

    /** The APPROVED, PAID and CLOSED runs of a legal entity for a period month (first day), in approval order. */
    List<RunInfo> approvedRuns(UUID legalEntityId, LocalDate periodMonth);
}
