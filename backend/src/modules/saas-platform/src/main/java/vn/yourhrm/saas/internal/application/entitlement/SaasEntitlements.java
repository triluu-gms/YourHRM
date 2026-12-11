package vn.yourhrm.saas.internal.application.entitlement;

import java.util.UUID;
import vn.yourhrm.shared.common.entitlement.Entitlements;

/** {@link Entitlements} over the entitlement resolver, as of today. */
class SaasEntitlements implements Entitlements {

    private final EntitlementService entitlements;

    SaasEntitlements(EntitlementService entitlements) {
        this.entitlements = entitlements;
    }

    @Override
    public boolean isEnabled(String featureKey, UUID legalEntityId) {
        return entitlements.capabilities(legalEntityId, null).isEnabled(featureKey);
    }

    @Override
    public Access access(String featureKey, UUID legalEntityId) {
        return entitlements.access(featureKey, legalEntityId);
    }
}
