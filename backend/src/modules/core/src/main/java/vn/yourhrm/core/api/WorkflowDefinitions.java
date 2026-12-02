package vn.yourhrm.core.api;

import java.util.Optional;
import java.util.UUID;

/**
 * Read API of the tenant's workflow definitions (BR-CORE-050/051, IF-CORE-P-04) for the modules that let a user pick
 * an approval flow by code, such as the approval flow of a payroll pay group. Evaluated in the current
 * {@code TenantContext}, without a user permission check (system-to-system).
 */
public interface WorkflowDefinitions {

    /**
     * @param status       ACTIVE or INACTIVE
     * @param usable       ACTIVE and with a PUBLISHED version that has not ended (valid today or from a later date)
     */
    record Definition(UUID id, String code, String processTypeCode, String status, boolean usable) {
    }

    /** The definition with this code (codes are unique per tenant), or empty. */
    Optional<Definition> find(String code);
}
