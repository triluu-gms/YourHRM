package vn.yourhrm.saas.internal.infra.identity;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.PlatformDb;

/**
 * The tenant of a Keycloak broker alias (unique platform-wide), read on the platform pool before any tenant is bound
 * (D-dev3-15: Keycloak's first-broker-login callback names the broker only). yhrm_platform may read just the alias and
 * the tenant of {@code saas.identity_provider_config} (V202701011700).
 */
@Component
public class SsoBrokerLookup {

    private final PlatformDb platform;

    public SsoBrokerLookup(PlatformDb platform) {
        this.platform = platform;
    }

    public Optional<UUID> tenantOf(String brokerAlias) {
        return platform.jdbc().sql("select tenant_id from saas.identity_provider_config where broker_alias = :a")
                .param("a", brokerAlias).query(UUID.class).optional();
    }
}
