package vn.yourhrm.recruitment.internal.opening;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * Port: the current line manager of an employee who applies on the internal job board (BR-REC-015,
 * D-rec-dev1-16). The default adapter {@link PeopleInternalApplicantManager} reads the reporting line
 * ({@code manager_employment_id} of the PRIMARY assignment) from People's {@code EmployeeDirectory}.
 */
public interface InternalApplicantManager {

    /** The manager's employment id on {@code asOf}; empty when there is none or People does not show it. */
    Optional<UUID> managerOf(UUID employmentId, LocalDate asOf);
}
