package vn.yourhrm.saas.internal.infra.identity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.identity.RealmTemplateSync;
import vn.yourhrm.saas.internal.application.tenant.IdentityProvisioning;

/**
 * Provisioning goes to Keycloak with the same service-account client as the {@code IdentityProvider} SPI
 * ({@code yhrm.saas.identity.provider=keycloak}, the default); {@code in-memory} (tests) or a blank base URL gives the
 * in-memory stand-in (which logs a warning at start-up). The realm of a DEDICATED tenant (SP-8 decision c) is created
 * by the realm-administration client {@code yhrm.saas.identity.keycloak.realm-admin.*} of the {@code master} realm;
 * without it only SHARED tenants can be provisioned.
 */
@Configuration(proxyBeanMethods = false)
class IdentityConfiguration {

    @Bean
    @ConditionalOnExpression("'${yhrm.saas.identity.provider:keycloak}' == 'keycloak'"
            + " && !'${yhrm.saas.identity.keycloak.base-url:}'.isBlank()")
    IdentityProvisioning keycloakIdentityProvisioning(
            @Value("${yhrm.saas.identity.keycloak.base-url}") String baseUrl,
            @Value("${yhrm.saas.identity.keycloak.realm:yourhrm}") String realm,
            @Value("${yhrm.saas.identity.keycloak.admin-realm:yourhrm}") String adminRealm,
            @Value("${yhrm.saas.identity.keycloak.client-id:yhrm-backend-admin}") String clientId,
            @Value("${yhrm.saas.identity.keycloak.client-secret:}") String clientSecret,
            @Value("${yhrm.saas.identity.keycloak.web-client-id:yourhrm-web}") String loginClientId,
            @Value("${yhrm.saas.identity.keycloak.org-domain-suffix:"
                    + KeycloakIdentityProvisioning.DEFAULT_ORG_DOMAIN_SUFFIX + "}") String orgDomainSuffix,
            @Value("${yhrm.saas.identity.keycloak.realm-admin.realm:master}") String realmAdminRealm,
            @Value("${yhrm.saas.identity.keycloak.realm-admin.client-id:}") String realmAdminClientId,
            @Value("${yhrm.saas.identity.keycloak.realm-admin.client-secret:}") String realmAdminSecret,
            @Value("${yhrm.saas.identity.keycloak.realm-admin.smtp-password:}") String smtpPassword,
            JsonMapper json) {
        return new KeycloakIdentityProvisioning(RestClient.builder(), baseUrl, realm, adminRealm, clientId, clientSecret,
                loginClientId, orgDomainSuffix, realmAdminRealm, realmAdminClientId, realmAdminSecret, smtpPassword,
                json);
    }

    /**
     * API client credentials in Keycloak (BR-SAAS-056, D-dev4-01): with the Keycloak identity adapters, unless
     * {@code yhrm.saas.api.credentials=local} (dev only; refused under a production profile).
     */
    @Bean
    @ConditionalOnExpression("'${yhrm.saas.identity.provider:keycloak}' == 'keycloak'"
            + " && !'${yhrm.saas.identity.keycloak.base-url:}'.isBlank()"
            + " && '${yhrm.saas.api.credentials:keycloak}' == 'keycloak'")
    vn.yourhrm.saas.internal.application.integration.ApiClientIdentity keycloakApiClientIdentity(
            @Value("${yhrm.saas.identity.keycloak.base-url}") String baseUrl,
            @Value("${yhrm.saas.identity.keycloak.realm:yourhrm}") String realm,
            @Value("${yhrm.saas.identity.keycloak.admin-realm:yourhrm}") String adminRealm,
            @Value("${yhrm.saas.identity.keycloak.client-id:yhrm-backend-admin}") String clientId,
            @Value("${yhrm.saas.identity.keycloak.client-secret:}") String clientSecret,
            @Value("${yhrm.saas.identity.keycloak.realm-admin.realm:master}") String realmAdminRealm,
            @Value("${yhrm.saas.identity.keycloak.realm-admin.client-id:}") String realmAdminClientId,
            @Value("${yhrm.saas.identity.keycloak.realm-admin.client-secret:}") String realmAdminSecret,
            @Value("${yhrm.saas.api.keycloak.issuer-base:}") String issuerBase,
            vn.yourhrm.shared.common.tenancy.TenantRealms realms, JsonMapper json) {
        return new KeycloakApiClientIdentity(RestClient.builder(), baseUrl, realm, adminRealm, clientId, clientSecret,
                realmAdminRealm, realmAdminClientId, realmAdminSecret, issuerBase, realms, json);
    }

    @Bean
    @ConditionalOnMissingBean(IdentityProvisioning.class)
    IdentityProvisioning inMemoryIdentityProvisioning() {
        return new InMemoryIdentityProvisioning();
    }

    /** Sync of the dedicated realms with the shared realm: over the same Keycloak as provisioning, else in memory. */
    @Bean
    RealmTemplateSync realmTemplateSync(IdentityProvisioning provisioning) {
        return provisioning instanceof KeycloakIdentityProvisioning k ? k.templateSync()
                : new InMemoryRealmTemplateSync();
    }
}
