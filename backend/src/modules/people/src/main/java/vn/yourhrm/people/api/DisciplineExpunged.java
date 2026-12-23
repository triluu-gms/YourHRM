package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.DisciplineExpunged} (BR-PPL-084, Dev3 ppl-p2): a discipline was expunged (art. 126 [verify-legal]),
 * automatically after its period without a new violation or early by the employer. The record is kept, marked
 * expunged. Consumers: reporting, Payroll (an EXTEND_RAISE expunged early ends the postponement).
 *
 * @param expungeKind AUTO | EARLY
 */
public record DisciplineExpunged(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID caseId, String sanctionCode, String expungeKind) implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.DisciplineExpunged";
    }
}
