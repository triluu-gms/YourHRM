package vn.yourhrm.shared.common.audit;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Receives the security events of the identity provider (sign-ins, failed sign-ins, lockouts, logouts, password and
 * MFA changes, revoked sessions) so they land in the tenant's audit store, {@code audit.audit_event} (BR-CORE-091:
 * "identity events are produced by saas-platform and written to Core's audit store"). Implemented by Core, which owns
 * the store and the security event types; SaaS declares it here because it may not depend on Core. Without an
 * implementation SaaS copies nothing (its security report still reads the provider live).
 */
public interface IdentitySecurityEvents {

    /**
     * Appends one event in its own transaction, in the context of {@code tenantId}.
     *
     * @return false when the type is not a BR-CORE-091 security event (nothing written)
     */
    boolean append(UUID tenantId, IdentityEvent event);

    /**
     * @param occurredAt    when the provider recorded it
     * @param type          the SaaS-normalised type: LOGIN, LOGIN_ERROR, LOCKOUT, LOGOUT, PASSWORD_CHANGED,
     *                      MFA_ENROLLED, MFA_REMOVED, SESSION_REVOKED (anything else is ignored)
     * @param identityId    the provider's subject
     * @param userAccountId the tenant user of that identity, when known
     * @param error         the provider's error code (e.g. {@code invalid_user_credentials}), never a secret
     * @param clientIp      address the provider saw (pii:P2, stored like the address of any audited request)
     * @param eventKey      stable key of the event at the provider (dedupe evidence)
     */
    record IdentityEvent(Instant occurredAt, String type, UUID identityId, UUID userAccountId, String error,
            String clientIp, String eventKey) {

        public IdentityEvent {
            Objects.requireNonNull(occurredAt, "occurredAt");
            Objects.requireNonNull(type, "type");
        }
    }
}
