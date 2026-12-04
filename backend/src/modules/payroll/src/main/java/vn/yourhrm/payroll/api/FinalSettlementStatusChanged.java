package vn.yourhrm.payroll.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code pay.FinalSettlementStatusChanged} (US-PAY-087): the final settlement of a leaver changed its status. No amounts
 * (D7). People also receives it through {@code SeparationSettlements} (the settlement clock).
 *
 * @param status         OPEN, CALCULATED, APPROVED, PAID, CLOSED or CANCELLED
 * @param previousStatus the status before, null for a new settlement
 * @param deadlineDate   the statutory payment deadline (termination date + working days, [verify-legal])
 * @param runId          the FINAL_SETTLEMENT run, null while none is calculated
 */
public record FinalSettlementStatusChanged(UUID tenantId, UUID legalEntityId, UUID settlementId, UUID employmentId,
        UUID personId, LocalDate terminationDate, String status, String previousStatus, LocalDate deadlineDate,
        UUID runId) implements PayrollEvent {

    public static final String TYPE = "pay.FinalSettlementStatusChanged";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "final_settlement";
    }

    @Override
    public UUID aggregateId() {
        return settlementId;
    }

    @Override
    public LocalDate effectiveDate() {
        return terminationDate;
    }
}
