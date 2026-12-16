package vn.yourhrm.saas.internal.application.analytics;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.RoleOption;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * The Core role codes a dashboard viewer holds today (D-dev4-16 (c)), read through {@link TenantUserDirectory} and
 * cached for {@code yhrm.saas.analytics.role-cache} (default 60 s). Bus consumer {@code saas.AnalyticsRoles}: Core's
 * {@code core.RoleAssignmentChanged} evicts that user, {@code core.RoleChanged} the whole tenant. Eviction is
 * idempotent, so no inbox row is kept. The cache is per instance: another instance sees a change at the latest
 * after the TTL.
 */
@Component
class ViewerRoles implements BusConsumer {

    static final String NAME = "saas.AnalyticsRoles";
    static final String ROLE_ASSIGNMENT = "core.RoleAssignmentChanged";
    static final String ROLE = "core.RoleChanged";

    private record Key(UUID tenantId, UUID userId) {
    }

    private final TenantUserDirectory directory;
    private final JsonMapper json;
    private final Cache<Key, Set<String>> cache;

    ViewerRoles(TenantUserDirectory directory, JsonMapper json,
            @Value("${yhrm.saas.analytics.role-cache:60s}") Duration ttl) {
        this.directory = directory;
        this.json = json;
        this.cache = Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(ttl).build();
    }

    /** Role codes of the user, valid today (empty for an unknown user). */
    Set<String> of(UUID tenantId, UUID userId) {
        return cache.get(new Key(tenantId, userId),
                k -> directory.find(tenantId, userId).map(DirectoryUser::roleCodes).orElse(Set.of()));
    }

    /** The roles a dashboard may be shown to: Core's catalogue, else the codes the tenant's users hold today. */
    List<RoleOption> catalogue(UUID tenantId) {
        List<RoleOption> roles = directory.roleCatalogue(tenantId);
        if (!roles.isEmpty()) {
            return roles;
        }
        TreeMap<String, RoleOption> held = new TreeMap<>();
        for (DirectoryUser u : directory.withIdentity(tenantId)) {
            u.roleCodes().forEach(c -> held.putIfAbsent(c, new RoleOption(c, c, c)));
        }
        return List.copyOf(held.values());
    }

    void evictUser(UUID tenantId, UUID userId) {
        cache.invalidate(new Key(tenantId, userId));
    }

    void evictTenant(UUID tenantId) {
        cache.asMap().keySet().removeIf(k -> k.tenantId().equals(tenantId));
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(ROLE_ASSIGNMENT, ROLE);
    }

    @Override
    public void handle(BusEvent event) {
        if (event.tenantId() == null) {
            return;
        }
        if (ROLE.equals(event.eventType())) {
            evictTenant(event.tenantId());
            return;
        }
        JsonNode p = json.readTree(event.payload());
        String user = p.path("userAccountId").asString(null);
        if (user == null) {
            evictTenant(event.tenantId());
        } else {
            evictUser(event.tenantId(), UUID.fromString(user));
        }
    }
}
