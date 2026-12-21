package vn.yourhrm.saas.internal.application.integration;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Refuses to start a production profile without the Keycloak API client adapter (PM decision D-dev4-01): the LOCAL
 * credential provider (secret hashes in {@code saas}) is for dev and tests only.
 */
@Component
class ApiCredentialProviderGuard {

    private static final Set<String> PRODUCTION = Set.of("prod", "production");

    ApiCredentialProviderGuard(Environment env, ObjectProvider<ApiClientIdentity> identity) {
        boolean production = Arrays.stream(env.getActiveProfiles())
                .anyMatch(p -> PRODUCTION.contains(p.toLowerCase(Locale.ROOT)));
        if (production && identity.getIfAvailable() == null) {
            throw new IllegalStateException("API client credentials must be held in Keycloak under a production"
                    + " profile (D-dev4-01): configure yhrm.saas.identity.keycloak.* and keep"
                    + " yhrm.saas.api.credentials=keycloak");
        }
    }
}
