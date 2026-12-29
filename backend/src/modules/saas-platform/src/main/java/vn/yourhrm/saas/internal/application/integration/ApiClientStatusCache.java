package vn.yourhrm.saas.internal.application.integration;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.integration.ApiClientStore.Client;

/**
 * Short cache of API client rows for the per-request status check of Keycloak tokens (D-dev4-01: revocation is
 * immediate although a JWT stays signed until it expires). Entries live 30 s; a change evicts the tenant's entries
 * here and, through the cache invalidation bus ({@code API_CLIENTS}), on every instance.
 */
@Component
public class ApiClientStatusCache {

    private record Key(UUID tenantId, UUID id) {
    }

    private final Cache<Key, Optional<Client>> cache = Caffeine.newBuilder().maximumSize(20_000)
            .expireAfterWrite(Duration.ofSeconds(30)).build();

    Optional<Client> get(UUID tenantId, UUID id, Supplier<Optional<Client>> loader) {
        return cache.get(new Key(tenantId, id), k -> loader.get());
    }

    public void evict(UUID tenantId) {
        cache.asMap().keySet().removeIf(k -> k.tenantId().equals(tenantId));
    }

    public void evictAll() {
        cache.invalidateAll();
    }
}
