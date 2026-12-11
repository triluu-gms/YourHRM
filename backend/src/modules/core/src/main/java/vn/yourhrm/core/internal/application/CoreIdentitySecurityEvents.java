package vn.yourhrm.core.internal.application;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.SecurityEvent;
import vn.yourhrm.core.api.AuditLog.SecurityEventType;
import vn.yourhrm.shared.common.audit.IdentitySecurityEvents;

/**
 * Writes the identity provider's events that SaaS copies (BR-CORE-091, P-27) as Core security events, so a tenant's
 * sign-in, MFA and password history is in its tamper-evident audit and found by the audit search's security filter.
 * The provider's time, type, error and event key go into the details (the audit row's own time is when it was copied).
 */
@Component
class CoreIdentitySecurityEvents implements IdentitySecurityEvents {

    /** Errors of a second factor (the e-mail OTP of the yhrm-email-otp extension, a TOTP code). */
    private static final Set<String> MFA_ERRORS = Set.of("expired_code", "invalid_totp", "invalid_otp");

    private final AuditLog audit;

    CoreIdentitySecurityEvents(AuditLog audit) {
        this.audit = audit;
    }

    @Override
    public boolean append(java.util.UUID tenantId, IdentityEvent e) {
        SecurityEventType type = map(e.type(), e.error());
        if (type == null) {
            return false;
        }
        Map<String, String> details = new LinkedHashMap<>();
        details.put("source", "IDENTITY_PROVIDER");
        details.put("providerType", e.type());
        details.put("eventAt", e.occurredAt().toString());
        if (e.error() != null) {
            details.put("error", e.error());
        }
        if ("LOCKOUT".equals(e.type())) {
            details.put("lockout", "true");
        }
        if (e.eventKey() != null) {
            details.put("eventKey", e.eventKey());
        }
        audit.recordSecurityEvent(new SecurityEvent(tenantId, type, e.userAccountId(),
                e.identityId() == null ? null : e.identityId().toString(), null, e.clientIp(), null, details));
        return true;
    }

    /** SaaS-normalised provider type → BR-CORE-091 type; null = not a security event. */
    static SecurityEventType map(String type, String error) {
        return switch (type) {
            case "LOGIN" -> SecurityEventType.LOGIN_SUCCEEDED;
            case "LOGIN_ERROR" -> error != null && MFA_ERRORS.contains(error) ? SecurityEventType.MFA_FAILED
                    : SecurityEventType.LOGIN_FAILED;
            case "LOCKOUT" -> SecurityEventType.LOGIN_FAILED;
            case "LOGOUT" -> SecurityEventType.LOGOUT;
            case "PASSWORD_CHANGED" -> SecurityEventType.PASSWORD_CHANGED;
            case "MFA_ENROLLED" -> SecurityEventType.MFA_ENROLLED;
            case "MFA_REMOVED" -> SecurityEventType.MFA_RESET;
            case "MFA_FAILED" -> SecurityEventType.MFA_FAILED;
            case "SESSION_REVOKED" -> SecurityEventType.SESSION_REVOKED;
            default -> null;
        };
    }
}
