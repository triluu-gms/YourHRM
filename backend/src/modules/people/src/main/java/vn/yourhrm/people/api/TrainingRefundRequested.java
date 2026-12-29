package vn.yourhrm.people.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.TrainingRefundRequested} (BR-PPL-101, process P8 step 6; Payroll BR-PAY-086 "training refund"): the
 * employee leaves before the end of a training commitment and owes a refund, to be recovered in the final settlement.
 * Published when the termination is scheduled (employee-initiated leave or dismissal) or when HR confirms the refund
 * after review. {@code effectiveDate} is the termination date (last day of employment).
 *
 * <p>Payload (D7): ids, dates and the refund amount (P2, needed by the settlement); no name, no comment.
 */
public record TrainingRefundRequested(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID bondId, UUID separationId, BigDecimal refundAmount, String currencyCode,
        String refundMethod, LocalDate commitmentStart, LocalDate commitmentEnd) implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.TrainingRefundRequested";
    }
}
