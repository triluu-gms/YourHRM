package vn.yourhrm.recruitment.internal.hire;

import java.time.LocalDate;
import java.util.UUID;

/**
 * In-process notice (inside the Recruitment transaction that recorded it, synchronous {@code @EventListener}) of what
 * happened to a hire, for the other parts of the slice (referral qualification BR-REC-057). Not an outbox event.
 *
 * @param kind ACCEPTED (People created the employee), STARTED (first working day), PROBATION_PASSED,
 *             PROBATION_FAILED, CANCELLED (no-show), WITHDRAWN (renege), TERMINATED
 */
public record HiringOutcome(String kind, UUID hireId, UUID applicationId, UUID employmentId, LocalDate date) {
}
