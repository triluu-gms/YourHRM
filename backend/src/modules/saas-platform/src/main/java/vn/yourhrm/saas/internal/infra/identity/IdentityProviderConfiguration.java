package vn.yourhrm.saas.internal.infra.identity;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider;
import vn.yourhrm.shared.common.tenancy.TenantRealms;

/**
 * Chooses the {@link IdentityProvider} adapter: {@code yhrm.saas.identity.provider=keycloak} (default, admin REST) or
 * {@code in-memory} (tests). There is no silent fallback: any other value leaves the bean missing and start-up fails.
 */
@Configuration(proxyBeanMethods = false)
class IdentityProviderConfiguration {

    @Bean
    @ConditionalOnProperty(name = "yhrm.saas.identity.provider", havingValue = "keycloak", matchIfMissing = true)
    IdentityProvider keycloakIdentityProvider(
            @Value("${yhrm.saas.identity.keycloak.base-url}") String baseUrl,
            @Value("${yhrm.saas.identity.keycloak.realm:yourhrm}") String realm,
            @Value("${yhrm.saas.identity.keycloak.client-id}") String clientId,
            @Value("${yhrm.saas.identity.keycloak.client-secret:}") String clientSecret,
            @Value("${yhrm.saas.identity.keycloak.realm-admin.realm:master}") String realmAdminRealm,
            @Value("${yhrm.saas.identity.keycloak.realm-admin.client-id:}") String realmAdminClientId,
            @Value("${yhrm.saas.identity.keycloak.realm-admin.client-secret:}") String realmAdminSecret,
            @Value("${yhrm.saas.identity.keycloak.web-client-id:yourhrm-web}") String webClientId,
            @Value("${yhrm.saas.identity.keycloak.breached-password-list:}") String breachedList,
            @Value("${yhrm.saas.identity.keycloak.timeout:10s}") Duration timeout,
            TenantRealms realms, JsonMapper json) {
        return new KeycloakIdentityProvider(baseUrl, realm, clientId, clientSecret, realmAdminRealm,
                realmAdminClientId, realmAdminSecret, webClientId, breachedList, realms, timeout, json);
    }

    @Bean
    @ConditionalOnProperty(name = "yhrm.saas.identity.provider", havingValue = "in-memory")
    InMemoryIdentityProvider inMemoryIdentityProvider() {
        return new InMemoryIdentityProvider();
    }
}
