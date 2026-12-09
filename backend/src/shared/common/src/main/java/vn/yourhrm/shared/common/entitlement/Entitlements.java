package vn.yourhrm.shared.common.entitlement;

import java.util.UUID;

/**
 * Feature availability of the bound tenant (BR-SAAS-008, PR-02), resolved by SaaS from the subscription, its
 * entitlements and the always-on baseline (R2-18). Implemented by the SaaS module; modules only read. The backend is
 * authoritative: endpoints declare {@code @Entitled} and are refused with {@code feature-not-entitled}.
 */
public interface Entitlements {

    /**
     * True when the tenant of the current {@code TenantContext} may use {@code featureKey} today, for
     * {@code legalEntityId} (null = tenant-wide).
     */
    boolean isEnabled(String featureKey, UUID legalEntityId);
}
