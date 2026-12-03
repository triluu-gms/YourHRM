package vn.yourhrm.payroll.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code pay.PayrollRunStatusChanged} (IF-PAY-P-05, ATT-C-19, US-PAY-027..041): a payroll run changed its business
 * status. No amounts (D7): consumers read the run through {@link PayrollRuns}. On APPROVED, {@code heldVersions} lists
 * the attendance versions the run consumed (T&amp;A locks them); on UNLOCKED those it gives back.
 *
 * @param status         DRAFT, CALCULATED, SUBMITTED, APPROVED, REJECTED, PAID, CLOSED, UNLOCKED or CANCELLED
 * @param previousStatus the status before, null for a new run
 */
public record PayrollRunStatusChanged(UUID tenantId, UUID legalEntityId, UUID runId, String runNo, UUID payGroupId,
        UUID payPeriodId, LocalDate periodMonth, String runType, String status, String previousStatus,
        List<HeldVersion> heldVersions) implements PayrollEvent {

    public static final String TYPE = "pay.PayrollRunStatusChanged";

    /** An attendance result version of the run (employment null = the PERIOD scope). */
    public record HeldVersion(UUID attPeriodId, int resultVersion, UUID employmentId) {
    }

    public PayrollRunStatusChanged {
        heldVersions = heldVersions == null ? List.of() : List.copyOf(heldVersions);
    }

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "payroll_run";
    }

    @Override
    public UUID aggregateId() {
        return runId;
    }

    @Override
    public LocalDate effectiveDate() {
        return periodMonth;
    }
}
