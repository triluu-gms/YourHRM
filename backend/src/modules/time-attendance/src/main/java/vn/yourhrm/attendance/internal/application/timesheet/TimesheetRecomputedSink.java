package vn.yourhrm.attendance.internal.application.timesheet;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Daily processing rewrote at least one day of {@code [from, to]} of the employment with a changed result (Dev4
 * ta-p2-r2, D-ta-dev4-08 / 09: a confirmation or sign-off given on the old figures must follow). Called once per
 * processed chunk, inside daily processing's T&amp;A transaction (in a savepoint: a failure is logged and never undoes
 * the days); implementations must be idempotent and never call back into daily processing. Optional.
 */
public interface TimesheetRecomputedSink {

    void recomputed(UUID employmentId, LocalDate from, LocalDate to);
}
