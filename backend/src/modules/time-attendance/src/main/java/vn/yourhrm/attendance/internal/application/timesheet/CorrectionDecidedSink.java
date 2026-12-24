package vn.yourhrm.attendance.internal.application.timesheet;

import java.util.UUID;

/**
 * A correction request reached its final outcome (APPROVED / APPLIED, REJECTED or CANCELLED) through
 * {@link CorrectionService#applyOutcome} (Dev4 ta-p2-r3, D-ta-r2-dev4-03: a dispute whose requests are all decided
 * may ask the employee to confirm the changed timesheet again). Called inside the T&amp;A transaction of the outcome,
 * after the day was recomputed, in a savepoint: a failure is logged and never undoes the outcome. Implementations must
 * be idempotent (the call is repeated for an outcome already applied). Optional.
 */
public interface CorrectionDecidedSink {

    void correctionDecided(UUID correctionId);
}
