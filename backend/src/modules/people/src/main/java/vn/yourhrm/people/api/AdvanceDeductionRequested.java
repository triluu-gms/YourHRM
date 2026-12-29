package vn.yourhrm.people.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.AdvanceDeductionRequested} (OUT-29, BR-PPL-112; Payroll IF-PAY-C-40, deduction order source
 * {@code people.AdvanceDeductionRequested}): a business cash advance is overdue and not settled, or the employee leaves
 * with an advance still open, and the employee consented to recover it from pay. {@code reason} is OVERDUE or
 * TERMINATION; {@code effectiveDate} is the request date (OVERDUE) or the termination date (TERMINATION).
 * {@code consentRef} references the consent evidence given with the advance request.
 *
 * <p>Payload (D7): ids, the advance number and the amount (P2); no purpose text.
 */
public record AdvanceDeductionRequested(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID advanceId, String advanceNo, BigDecimal amount, String currencyCode,
        String reason, String consentRef, Instant consentedAt) implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.AdvanceDeductionRequested";
    }
}
