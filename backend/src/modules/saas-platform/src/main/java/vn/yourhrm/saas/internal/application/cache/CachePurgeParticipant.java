package vn.yourhrm.saas.internal.application.cache;

import java.util.List;
import java.util.UUID;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.api.TenantPurgeParticipant;
import vn.yourhrm.saas.internal.application.cache.CacheInvalidation.Kind;

/**
 * The tenant purge's cache step (D-dev2-10): Valkey holds no tenant values (it only carries invalidation messages,
 * ADR-0010 §4); the values live in each instance's Caffeine caches. The purge therefore broadcasts an eviction of
 * every per-tenant cache of the tenant, over Valkey when it is deployed ({@code valkey} in the certificate) or on this
 * instance only ({@code local-cache}). Returns the number of evictions broadcast.
 */
@Component
@Order(100)
class CachePurgeParticipant implements TenantPurgeParticipant {

    static final List<Kind> PER_TENANT = List.of(Kind.LEGAL_OVERRIDES, Kind.ENTITLEMENTS, Kind.TOGGLES, Kind.QUOTAS);

    private final CacheInvalidationBus bus;

    CachePurgeParticipant(CacheInvalidationBus bus) {
        this.bus = bus;
    }

    @Override
    public String store() {
        return bus instanceof ValkeyCacheInvalidationBus ? "valkey" : "local-cache";
    }

    @Override
    public long purge(UUID tenantId) {
        for (Kind k : PER_TENANT) {
            bus.broadcast(new CacheInvalidation(k, tenantId));
        }
        return PER_TENANT.size();
    }
}
