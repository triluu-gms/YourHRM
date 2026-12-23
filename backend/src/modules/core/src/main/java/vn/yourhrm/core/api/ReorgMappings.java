package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The employee mappings of an activated reorganisation package (BR-CORE-014, GAP-053), for People: on
 * {@code core.ReorgActivated} People reads {@link #employeeMappings}, moves each assignment to its target unit (and
 * position) from the effective date and reports the outcome with {@link #mappingCompleted} (or the
 * {@code people.ReorgMappingCompleted} event, which Core's bus consumer turns into the same call). Core then sets the
 * package ACTIVE (no failure) or ACTIVATED_WITH_ERRORS. Evaluated in the current {@code TenantContext}.
 */
public interface ReorgMappings {

    record EmployeeMapping(UUID mappingId, UUID employmentId, UUID assignmentKey, UUID fromOrgUnitId,
            UUID toOrgUnitId, UUID toPositionId, LocalDate effectiveDate, String status) {
    }

    // CORE-INTEGRATE: People consumes core.ReorgActivated, reads these and moves the assignments.
    List<EmployeeMapping> employeeMappings(UUID packageId);

    /** One failed employee mapping as reported by People. */
    record Failure(UUID employmentId, String error) {
    }

    /** Idempotent: a package already ACTIVE / ACTIVATED_WITH_ERRORS is left as it is. */
    void mappingCompleted(UUID packageId, int moved, List<Failure> failures);
}
