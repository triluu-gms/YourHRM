package vn.yourhrm.recruitment.internal.opening;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.EmployeeDirectory;

/**
 * {@link InternalApplicantManager} from People's {@link EmployeeDirectory}: the {@code managerEmploymentId} of the
 * applicant's PRIMARY assignment valid on the date.
 *
 * <p>Interim (D-rec-r2-dev1-01): {@code EmployeeDirectory.snapshot} is evaluated with the caller's
 * {@code hr.employee.view} scope, and the vendor ESS role does not hold it. The manager is therefore found only where
 * the tenant gives employees {@code hr.employee.view} on SELF; otherwise the lookup is empty and no notification is
 * sent. People needs an unscoped "current manager of an employment" lookup (like {@code approvalSubject}).
 */
@Component
class PeopleInternalApplicantManager implements InternalApplicantManager {

    private final ObjectProvider<EmployeeDirectory> directory;

    PeopleInternalApplicantManager(ObjectProvider<EmployeeDirectory> directory) {
        this.directory = directory;
    }

    @Override
    public Optional<UUID> managerOf(UUID employmentId, LocalDate asOf) {
        EmployeeDirectory dir = directory.getIfAvailable();
        if (dir == null || employmentId == null) {
            return Optional.empty();
        }
        return dir.snapshot(employmentId, asOf, null)
                .map(EmployeeDirectory.EmployeeSnapshot::primaryAssignment)
                .map(EmployeeDirectory.AssignmentSummary::managerEmploymentId)
                .filter(m -> !m.equals(employmentId));
    }
}
