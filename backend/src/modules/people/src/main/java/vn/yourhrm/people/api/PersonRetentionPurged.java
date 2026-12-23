package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.PersonRetentionPurged} (BR-PPL-154, Dev2 ppl-p2): the retention purge anonymised a former employee's
 * personal data after separation. RESTRICTED: optional data cleared while the statutory records are kept; FULL: the
 * labour-record retention is over and the identity is anonymised. Consumers (Payroll, T&amp;A, Recruitment) purge their
 * own copies by the same rule. Payload: ids and dates only.
 *
 * @param mode RESTRICTED or FULL
 */
public record PersonRetentionPurged(UUID tenantId, UUID personId, String mode, LocalDate lastEmploymentEnd,
        LocalDate retainedUntil, LocalDate effectiveDate) implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.PersonRetentionPurged";
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public UUID employmentId() {
        return null;
    }
}
