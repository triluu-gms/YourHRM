package vn.yourhrm.saas.internal.application.integration;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Where API client credentials live (BR-SAAS-056, PM decision D-dev4-01): each secret generation of an API client is
 * a confidential client with a service account in the tenant's Keycloak realm (shared realm, or the dedicated realm
 * of a DEDICATED tenant), carrying a hard-coded {@code tid} claim and no roles (ADR-0005 §3). YourHRM keeps only
 * metadata in {@code saas.api_client}. Without this bean (dev / tests: {@code yhrm.saas.identity.provider=in-memory})
 * the LOCAL credential provider of {@link ApiClientService} is used, which start-up refuses under a production
 * profile.
 */
public interface ApiClientIdentity {

    /** One secret generation: the Keycloak client and its secret (shown once, never stored by YourHRM). */
    record Generation(String realm, String clientUuid, String idpClientId, String secret) {
    }

    record AccessToken(String token, long expiresInSeconds) {
    }

    /** A verified access token: its client ({@code azp}), tenant claim, expiry and scope claim. */
    record Verified(String idpClientId, UUID tenantId, Instant expiresAt, Set<String> scopes) {
    }

    /** Creates the Keycloak client of a new secret generation in the tenant's realm. */
    Generation register(UUID tenantId, String publicClientId, String name, Duration tokenTtl);

    /** Deletes a secret generation (revocation, end of the rotation grace window); a missing client is fine. */
    void delete(String realm, String clientUuid);

    /** Client-credentials grant at the realm's token endpoint; empty when Keycloak refuses the credential. */
    Optional<AccessToken> token(String realm, String idpClientId, String secret);

    /** A Keycloak access token of an accepted realm, signature and expiry checked against the realm's JWKS. */
    Optional<Verified> verify(String jwt);
}
