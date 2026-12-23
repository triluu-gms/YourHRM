package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code people.ReorgMappingCompleted} (Dev1 ppl-p2, BR-PPL-039): People has run the employee mapping of an activated
 * Core reorganisation package. {@code moved} employees got a new assignment version (each with its own
 * {@code people.AssignmentChanged} and decision); {@code failures} is the fix list (employment id and error code).
 * Published again after HR fixes rows and re-runs the batch. Package-level: no person, no employment, no legal
 * entity (a package may span several). No P3 (D7).
 *
 * @param batchId the People batch holding the rows ({@code /api/v1/people/mass-changes/{batchId}})
 */
public record ReorgMappingCompleted(UUID tenantId, UUID packageId, String packageCode, LocalDate effectiveDate,
        UUID batchId, int total, int moved, int failed, int skipped, List<Failure> failures) implements PeopleEvent {

    /** One employee People could not move. */
    public record Failure(UUID employmentId, String errorCode) {
    }

    @Override
    public String eventType() {
        return "people.ReorgMappingCompleted";
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public UUID personId() {
        return null;
    }

    @Override
    public UUID employmentId() {
        return null;
    }
}
