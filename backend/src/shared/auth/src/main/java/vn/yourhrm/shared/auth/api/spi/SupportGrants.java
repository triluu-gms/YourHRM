package vn.yourhrm.shared.auth.api.spi;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * SPI for platform support grants ({@code saas.support_grant}, BR-SAAS-034/035), implemented by the SaaS module,
 * which alone reads that table. Core asks it on every request of an operator token (BR-CORE-041). Without an
 * implementation every support session is refused (fail closed).
 */
public interface SupportGrants {

    /** The grant {@code grantId} of {@code tenantId}, whatever its status. */
    Optional<Grant> find(UUID tenantId, UUID grantId);

    /**
     * Records one accepted operator request under {@code grant} in the operator access log (BR-SAAS-037), called by
     * Core right after it validated the grant and wrote the request to the tenant audit ({@code auditEventId}). The
     * first request starts the session. Runs in the grant's tenant context. Default: nothing is recorded.
     */
    default void recordAccess(Grant grant, Access access) {
    }

    /**
     * The open "view as user" session of {@code grantId} (BR-SAAS-035), read in the grant's tenant context. Core asks
     * it only for a usable grant. Default: none.
     */
    default Optional<Impersonation> impersonation(UUID tenantId, UUID grantId) {
        return Optional.empty();
    }

    /**
     * @param sessionId     the impersonation session
     * @param userAccountId tenant user the operator views as
     * @param readWrite     writes allowed (only when the grant is READ_WRITE too); default read only
     */
    record Impersonation(UUID sessionId, UUID userAccountId, boolean readWrite) {
    }

    /**
     * @param method       HTTP method
     * @param path         request path (no query string)
     * @param auditEventId the {@code audit.audit_event} row of the request, if known
     * @param refusal      why the request was refused (logged attempt, D-dev3-07), null when it runs
     */
    record Access(String method, String path, UUID auditEventId, String refusal) {

        public Access(String method, String path, UUID auditEventId) {
            this(method, path, auditEventId, null);
        }
    }

    /**
     * @param status            REQUESTED | APPROVED | REJECTED | ACTIVE | EXPIRED | REVOKED
     * @param modules           module codes covered (core, ppl, att, pay, rec, saas)
     * @param readWrite         access mode READ_WRITE (otherwise READ)
     * @param includesSensitive unmask sensitive data
     * @param approvedBy        tenant user who approved, null while requested
     */
    record Grant(UUID id, UUID tenantId, UUID operatorId, String ticketRef, Set<String> modules, boolean readWrite,
            boolean includesSensitive, String status, UUID approvedBy, Instant validFrom, Instant validTo) {

        public Grant {
            modules = Set.copyOf(modules);
        }

        /** Usable now: approved by the tenant and inside its window. */
        public boolean usableAt(Instant now) {
            return ("APPROVED".equals(status) || "ACTIVE".equals(status)) && approvedBy != null
                    && !now.isBefore(validFrom) && now.isBefore(validTo);
        }
    }
}
