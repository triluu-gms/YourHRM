package vn.yourhrm.shared.common.audit;

import java.util.Map;
import java.util.UUID;

/**
 * Appends a platform event to a tenant's audit store ({@code audit.audit_event}, BR-SAAS-085): SaaS writes the
 * operator accesses it records outside a request of the tenant API (support session end, break-glass) there too, so the
 * tenant's tamper-evident trail is complete. Implemented by Core, which owns the store; SaaS declares it here because
 * it may not depend on Core. Without an implementation nothing is written (callers then keep their own log only).
 */
public interface TenantAuditTrail {

    /**
     * Appends one event in its own transaction, in the context of {@code tenantId}.
     *
     * @param operatorId     platform operator, null for unattended platform work (actor SYSTEM)
     * @param supportGrantId the support grant it happened under, null for break-glass
     * @param action         e.g. {@code SUPPORT_SESSION_END}, {@code BREAK_GLASS_ACCESS}
     * @param details        masked summary values only (never P3, never amounts)
     * @return the id of the audit event
     */
    UUID append(UUID tenantId, UUID operatorId, UUID supportGrantId, String action, String objectType,
            UUID objectId, Map<String, String> details);
}
