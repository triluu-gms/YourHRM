package vn.yourhrm.shared.auth.api.spi;

import java.util.Optional;
import java.util.UUID;

/**
 * The work e-mail of a person, read by Core when it provisions the user account of a new hire (BR-CORE-030, P-04 step
 * 1: login = work e-mail, else the employee number). Implemented by People ({@code hr.person_contact} WORK_EMAIL,
 * primary first); declared here because Core may not depend on People. Called under the tenant context of the caller.
 * The address is pii:P1.
 */
public interface WorkEmails {

    Optional<String> workEmail(UUID tenantId, UUID personId);
}
