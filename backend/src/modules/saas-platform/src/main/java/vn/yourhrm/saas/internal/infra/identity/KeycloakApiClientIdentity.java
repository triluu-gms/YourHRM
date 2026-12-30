package vn.yourhrm.saas.internal.infra.identity;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.security.SecureRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.integration.ApiClientIdentity;
import vn.yourhrm.shared.common.tenancy.TenantRealms;

/**
 * Keycloak adapter of {@link ApiClientIdentity} (D-dev4-01): admin REST through the same service accounts as the
 * identity adapters ({@link KeycloakAdmin}); each secret generation is a confidential client
 * {@code <publicClientId>-<6 hex>} with only the client-credentials grant, {@code fullScopeAllowed=false} (no roles in
 * the token), the access-token lifespan of {@code yhrm.saas.api.token-ttl} (D-dev4-02) and a hard-coded {@code tid}
 * claim mapper. Tokens are verified locally: issuer {@code <issuer-base>/realms/<realm>} of the shared realm or a
 * dedicated tenant realm, signature against that realm's cached JWKS.
 */
public class KeycloakApiClientIdentity implements ApiClientIdentity {

    private static final Logger log = LoggerFactory.getLogger(KeycloakApiClientIdentity.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    static final String MARKER_ATTRIBUTE = "yhrm_api_client";

    private final RestClient http;
    private final KeycloakAdmin admin;
    private final TenantRealms realms;
    private final String issuerBase;
    private final Map<String, JwtDecoder> decoders = new ConcurrentHashMap<>();

    public KeycloakApiClientIdentity(RestClient.Builder builder, String baseUrl, String realm, String adminRealm,
            String clientId, String clientSecret, String realmAdminRealm, String realmAdminClientId,
            String realmAdminSecret, String issuerBase, TenantRealms realms, JsonMapper json) {
        this.http = builder.build();
        this.admin = new KeycloakAdmin(http, json, baseUrl, realm, adminRealm, clientId, clientSecret,
                realmAdminRealm, realmAdminClientId, realmAdminSecret);
        this.realms = realms;
        this.issuerBase = (issuerBase == null || issuerBase.isBlank() ? baseUrl : issuerBase).replaceAll("/+$", "");
    }

    @Override
    public Generation register(UUID tenantId, String publicClientId, String name, Duration tokenTtl) {
        String realm = realms.dedicatedRealm(tenantId).orElse(null);
        byte[] suffix = new byte[3];
        RANDOM.nextBytes(suffix);
        String idpClientId = publicClientId + "-" + HexFormat.of().formatHex(suffix);
        Map<String, Object> mapperConfig = new LinkedHashMap<>();
        mapperConfig.put("claim.name", "tid");
        mapperConfig.put("claim.value", tenantId.toString());
        mapperConfig.put("jsonType.label", "String");
        mapperConfig.put("access.token.claim", "true");
        mapperConfig.put("id.token.claim", "false");
        mapperConfig.put("userinfo.token.claim", "false");
        mapperConfig.put("introspection.token.claim", "true");
        Map<String, Object> client = new LinkedHashMap<>();
        client.put("clientId", idpClientId);
        client.put("name", "YourHRM API: " + name);
        client.put("description", "Public API client " + publicClientId + " of tenant " + tenantId
                + " (BR-SAAS-056); managed by YourHRM, do not edit");
        client.put("enabled", true);
        client.put("protocol", "openid-connect");
        client.put("publicClient", false);
        client.put("clientAuthenticatorType", "client-secret");
        client.put("serviceAccountsEnabled", true);
        client.put("standardFlowEnabled", false);
        client.put("implicitFlowEnabled", false);
        client.put("directAccessGrantsEnabled", false);
        client.put("fullScopeAllowed", false);
        client.put("defaultClientScopes", List.of());
        client.put("optionalClientScopes", List.of());
        client.put("attributes", Map.of("access.token.lifespan", String.valueOf(tokenTtl.toSeconds()),
                MARKER_ATTRIBUTE, "true", "yhrm_tenant_id", tenantId.toString(),
                "yhrm_public_client_id", publicClientId));
        client.put("protocolMappers", List.of(Map.of("name", "tid", "protocol", "openid-connect",
                "protocolMapper", "oidc-hardcoded-claim-mapper", "config", mapperConfig)));
        String bearer = "Bearer " + admin.token(realm);
        URI location = http.post().uri(admin.url(realm, "/clients")).header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON).body(client).retrieve().toBodilessEntity().getHeaders()
                .getLocation();
        if (location == null) {
            throw new IllegalStateException("Keycloak did not return the new client's location");
        }
        String path = location.getPath();
        String uuid = path.substring(path.lastIndexOf('/') + 1);
        try {
            JsonNode secret = http.get().uri(admin.url(realm, "/clients/" + uuid + "/client-secret"))
                    .header(HttpHeaders.AUTHORIZATION, bearer).retrieve().body(JsonNode.class);
            String value = secret == null ? null : secret.path("value").asString(null);
            if (value == null || value.isBlank()) {
                throw new IllegalStateException("Keycloak returned no client secret");
            }
            return new Generation(realm, uuid, idpClientId, value);
        } catch (RuntimeException e) {
            delete(realm, uuid);
            throw e;
        }
    }

    @Override
    public void delete(String realm, String clientUuid) {
        if (clientUuid == null) {
            return;
        }
        try {
            http.delete().uri(admin.url(realm, "/clients/" + clientUuid))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm)).retrieve().toBodilessEntity();
        } catch (HttpClientErrorException.NotFound e) {
            log.debug("Keycloak client {} already gone", clientUuid);
        }
    }

    @Override
    public Optional<AccessToken> token(String realm, String idpClientId, String secret) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", idpClientId);
        form.add("client_secret", secret);
        try {
            JsonNode t = http.post().uri(admin.baseUrl() + "/realms/" + admin.realm(realm)
                            + "/protocol/openid-connect/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(JsonNode.class);
            if (t == null || t.path("access_token").asString(null) == null) {
                return Optional.empty();
            }
            return Optional.of(new AccessToken(t.path("access_token").asString(), t.path("expires_in").asLong(0)));
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode().value() == 400 || e.getStatusCode().value() == 401) {
                return Optional.empty();
            }
            throw e;
        }
    }

    @Override
    public Optional<Verified> verify(String jwt) {
        String realm = realmOf(jwt);
        if (realm == null) {
            return Optional.empty();
        }
        Jwt token;
        try {
            token = decoders.computeIfAbsent(realm, this::decoder).decode(jwt);
        } catch (JwtException e) {
            return Optional.empty();
        }
        String azp = token.getClaimAsString("azp");
        String tid = token.getClaimAsString("tid");
        if (azp == null || tid == null) {
            return Optional.empty();
        }
        UUID tenant;
        try {
            tenant = UUID.fromString(tid);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        Set<String> scopes = new LinkedHashSet<>();
        String scope = token.getClaimAsString("scope");
        if (scope != null && !scope.isBlank()) {
            scopes.addAll(List.of(scope.strip().split("\\s+")));
        }
        Instant exp = token.getExpiresAt();
        return Optional.of(new Verified(azp, tenant, exp, Set.copyOf(scopes)));
    }

    /** The realm named by the unverified {@code iss} claim, when it is the shared realm or a dedicated one. */
    String realmOf(String jwt) {
        String[] parts = jwt == null ? new String[0] : jwt.split("\\.");
        if (parts.length != 3) {
            return null;
        }
        try {
            JsonNode claims = JsonMapper.builder().build().readTree(new String(Base64.getUrlDecoder()
                    .decode(parts[1]), StandardCharsets.UTF_8));
            String iss = claims.path("iss").asString(null);
            String prefix = issuerBase + "/realms/";
            if (iss == null || !iss.startsWith(prefix)) {
                return null;
            }
            String realm = iss.substring(prefix.length());
            return realm.equals(admin.sharedRealm()) || KeycloakAdmin.isDedicated(realm) ? realm : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private JwtDecoder decoder(String realm) {
        NimbusJwtDecoder d = NimbusJwtDecoder.withJwkSetUri(admin.baseUrl() + "/realms/" + realm
                + "/protocol/openid-connect/certs").build();
        d.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuerBase + "/realms/" + realm));
        return d;
    }
}
