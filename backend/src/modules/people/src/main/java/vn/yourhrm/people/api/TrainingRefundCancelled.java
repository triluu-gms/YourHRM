package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.TrainingRefundCancelled} (BR-PPL-101): a requested training refund no longer applies (the termination
 * was cancelled, or HR waived the refund); the final settlement drops it. {@code effectiveDate} is the termination
 * date of the refund it cancels.
 *
 * @param reason TERMINATION_CANCELLED | WAIVED
 */
public record TrainingRefundCancelled(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID bondId, UUID separationId, String reason) implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.TrainingRefundCancelled";
    }
}
