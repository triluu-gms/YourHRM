package vn.yourhrm.saas.internal.infra.identity;

import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An admin access token of one confidential service-account client (client credentials grant), cached until shortly
 * before it expires. Two are in use (SP-8 decision c): the client of the shared realm ({@code yhrm-backend-admin},
 * realm-management roles of {@code yourhrm} only) and the realm-administration client of the {@code master} realm
 * ({@code yhrm-realm-admin}, role {@code create-realm}), which creates the realm of a DEDICATED tenant and, as its
 * creator, administers it (Keycloak grants the creator the new realm's management roles).
 *
 * <p>Never logs the secret, the token or a response body.
 */
final class KeycloakAdminToken {

    private static final Logger log = LoggerFactory.getLogger(KeycloakAdminToken.class);

    private final RestClient http;
    private final JsonMapper json;
    private final String tokenUrl;
    private final String clientId;
    private final String clientSecret;
    private String token;
    private Instant expiry = Instant.EPOCH;

    KeycloakAdminToken(RestClient http, JsonMapper json, String baseUrl, String realm, String clientId,
            String clientSecret) {
        this.http = http;
        this.json = json;
        this.tokenUrl = baseUrl + "/realms/" + realm + "/protocol/openid-connect/token";
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    /** True when a client is configured (a blank client id disables that credential). */
    boolean configured() {
        return clientId != null && !clientId.isBlank();
    }

    String clientId() {
        return clientId;
    }

    /**
     * Drops the cached token. Keycloak checks admin rights against the roles IN the token, so a token issued before
     * this client created a realm does not yet carry that realm's management roles.
     */
    synchronized void invalidate() {
        token = null;
        expiry = Instant.EPOCH;
    }

    synchronized String get() {
        if (token != null && Instant.now().isBefore(expiry)) {
            return token;
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret == null ? "" : clientSecret);
        try {
            String body = http.post().uri(tokenUrl).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                    .retrieve().body(String.class);
            JsonNode t = json.readTree(body);
            token = t.path("access_token").asString();
            expiry = Instant.now().plusSeconds(Math.max(10, t.path("expires_in").asLong(60) - 15));
            return token;
        } catch (RestClientResponseException e) {
            log.warn("Keycloak admin token refused for client {}: HTTP {}", clientId, e.getStatusCode().value());
            throw KeycloakIdentityProvider.IdentityProviderException.of("token", e);
        }
    }
}
