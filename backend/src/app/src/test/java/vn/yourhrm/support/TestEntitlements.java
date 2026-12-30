package vn.yourhrm.support;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Stand-in for the SaaS entitlement resolver (tests only, BR-SAAS-008): every feature is ENABLED unless a test set
 * another {@link Access} for its tenant (or for one of its legal entities), so tests sharing the Spring context never
 * see each other's subscription and {@code @Entitled} endpoints can be exercised against real controllers.
 */
public class TestEntitlements implements Entitlements {

    private static final Map<UUID, Map<String, Access>> ACCESS = new ConcurrentHashMap<>();

    /** {@code featureKey} for the whole tenant (and every request that names no legal entity). */
    public static void set(UUID tenant, String featureKey, Access access) {
        ACCESS.computeIfAbsent(tenant, t -> new ConcurrentHashMap<>()).put(featureKey, access);
    }

    /** {@code featureKey} for one legal entity; the others keep the tenant's answer. */
    public static void set(UUID tenant, String featureKey, UUID legalEntityId, Access access) {
        ACCESS.computeIfAbsent(tenant, t -> new ConcurrentHashMap<>()).put(featureKey + "@" + legalEntityId, access);
    }

    @Override
    public boolean isEnabled(String featureKey, UUID legalEntityId) {
        return access(featureKey, legalEntityId) == Access.ENABLED;
    }

    @Override
    public Access access(String featureKey, UUID legalEntityId) {
        Map<String, Access> tenant = ACCESS.getOrDefault(TenantContext.current().tenantId(), Map.of());
        Access forLegalEntity = legalEntityId == null ? null : tenant.get(featureKey + "@" + legalEntityId);
        return forLegalEntity != null ? forLegalEntity : tenant.getOrDefault(featureKey, Access.ENABLED);
    }
}
