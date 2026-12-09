package vn.yourhrm.shared.common.privacy;

import java.util.Optional;
import java.util.UUID;

/**
 * Who the data subjects are, for the SaaS privacy registers (consent, DSR): implemented by People, the system of
 * record of persons. SaaS never reads {@code hr.*}. Without an implementation ESS consent / DSR pages answer 404 and
 * the DPO cannot record for an unknown subject.
 */
public interface DataSubjectDirectory {

    /**
     * The person of the signed-in ESS user, taken from the SELF scope of {@code permission} (Core's user ↔
     * employment link), never from a request parameter. Empty when the user is not linked to an employee record.
     */
    Optional<UUID> selfPersonId(String permission);

    /** Whether the subject exists in the current tenant. */
    boolean exists(String subjectType, UUID subjectId);
}
