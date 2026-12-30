package vn.yourhrm.saas.internal.application.support;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Alerts for the vendor's security team (D-dev3-12): break-glass approved without a SECURITY_OFFICER, its post-review
 * overdue, a tenant notice overdue. The content is an alert type, the request id, tenant ids, a deadline and a console
 * link: never personal or business data (BR-SAAS-024). The default adapter e-mails the configured security mailbox
 * ({@code yhrm.saas.security.alert-recipients}) through the platform mail relay; a chat/pager adapter can follow on the
 * same port. Raising an alert never fails the caller.
 */
public interface OperatorAlerts {

    enum Type {
        BREAK_GLASS_REVIEW_REQUIRED, BREAK_GLASS_REVIEW_OVERDUE, BREAK_GLASS_NOTICE_OVERDUE
    }

    record Alert(Type type, UUID requestId, String incidentRef, List<UUID> tenantIds, Instant dueAt, String link) {
    }

    /** Sends after the current transaction commits (at once without one). */
    void raise(Alert alert);
}
