package vn.yourhrm.shared.common.entitlement;

import java.util.UUID;

/**
 * Feature availability of the bound tenant (BR-SAAS-008, PR-02), resolved by SaaS from the subscription, its
 * entitlements and the always-on baseline (R2-18). Implemented by the SaaS module; modules only read. The backend is
 * authoritative: endpoints declare {@code @Entitled} and are refused with {@code feature-not-entitled}, or, for a
 * feature whose subscription ended, accept reads only ({@code feature-read-only}, US-SAAS-007: an ended module's data
 * is never deleted, it becomes read-only).
 */
public interface Entitlements {

    /** What the tenant may do with a feature today. */
    enum Access {
        /** Entitled today. */
        ENABLED,
        /** Not entitled today, but it was before (an ended module or add-on): its data may be read, not changed. */
        READ_ONLY,
        /** Never entitled (not bought). */
        NONE
    }

    /**
     * True when the tenant of the current {@code TenantContext} may use {@code featureKey} today, for
     * {@code legalEntityId} (null = tenant-wide).
     */
    boolean isEnabled(String featureKey, UUID legalEntityId);

    /**
     * {@link Access} to {@code featureKey} today for {@code legalEntityId}; null = a request that names no legal
     * entity, ENABLED when the feature is on tenant-wide or for at least one legal entity. An implementation that does
     * not know the past answers NONE rather than READ_ONLY.
     */
    default Access access(String featureKey, UUID legalEntityId) {
        return isEnabled(featureKey, legalEntityId) ? Access.ENABLED : Access.NONE;
    }
}
