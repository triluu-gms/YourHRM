package vn.yourhrm.saas.internal.infra.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.integration.ApiClientIdentity;

/**
 * D-dev4-01 adapter against a fake Keycloak (admin REST, token endpoint, JWKS): the client representation (service
 * account only, no full scope, token lifespan, tid mapper), the client-credentials exchange, local JWT verification
 * (signature, issuer of an accepted realm, tid) and deletion. {@code KeycloakLiveTest} runs the same on a real one.
 */
class KeycloakApiClientIdentityTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    HttpServer server;
    String base;
    RSAKey key;
    final Map<String, JsonNode> clients = new ConcurrentHashMap<>();      // uuid -> representation
    final Map<String, String> secrets = new ConcurrentHashMap<>();         // clientId -> secret

    @BeforeEach
    void start() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("k1").generate();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/realms/yourhrm/protocol/openid-connect/token", this::token);
        server.createContext("/realms/yourhrm/protocol/openid-connect/certs", ex -> answer(ex, 200,
                new JWKSet(key.toPublicJWK()).toString()));
        server.createContext("/admin/realms/yourhrm/clients", this::admin);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void registersExchangesVerifiesAndDeletes() throws Exception {
        KeycloakApiClientIdentity kc = new KeycloakApiClientIdentity(RestClient.builder(), base, "yourhrm", "yourhrm",
                "yhrm-backend-admin", "admin-secret", "master", "", "", "", t -> Optional.empty(), JSON);
        UUID tenant = UUID.randomUUID();
        ApiClientIdentity.Generation g = kc.register(tenant, "yhc_0123456789abcdef01234567", "ERP",
                Duration.ofMinutes(15));
        assertThat(g.realm()).isNull();
        assertThat(g.idpClientId()).matches("yhc_0123456789abcdef01234567-[0-9a-f]{6}");
        JsonNode rep = clients.get(g.clientUuid());
        assertThat(rep.path("serviceAccountsEnabled").asBoolean()).isTrue();
        assertThat(rep.path("standardFlowEnabled").asBoolean()).isFalse();
        assertThat(rep.path("directAccessGrantsEnabled").asBoolean()).isFalse();
        assertThat(rep.path("fullScopeAllowed").asBoolean()).as("no roles in the token").isFalse();
        assertThat(rep.path("attributes").path("access.token.lifespan").asString()).isEqualTo("900");
        assertThat(rep.path("protocolMappers").get(0).path("config").path("claim.value").asString())
                .isEqualTo(tenant.toString());

        ApiClientIdentity.AccessToken t = kc.token(null, g.idpClientId(), g.secret()).orElseThrow();
        ApiClientIdentity.Verified v = kc.verify(t.token()).orElseThrow();
        assertThat(v.idpClientId()).isEqualTo(g.idpClientId());
        assertThat(v.tenantId()).isEqualTo(tenant);
        assertThat(kc.token(null, g.idpClientId(), "wrong")).isEmpty();

        // a forged signature, a foreign issuer, a token without tid: refused
        RSAKey other = new RSAKeyGenerator(2048).keyID("k1").generate();
        assertThat(kc.verify(jwt(other, base + "/realms/yourhrm", g.idpClientId(), tenant.toString()))).isEmpty();
        assertThat(kc.verify(jwt(key, base + "/realms/evil", g.idpClientId(), tenant.toString()))).isEmpty();
        assertThat(kc.verify(jwt(key, "https://elsewhere/realms/yourhrm", g.idpClientId(), tenant.toString())))
                .isEmpty();
        assertThat(kc.verify(jwt(key, base + "/realms/yourhrm", g.idpClientId(), null))).isEmpty();
        assertThat(kc.verify("not.a.jwt")).isEmpty();

        kc.delete(null, g.clientUuid());
        assertThat(clients).doesNotContainKey(g.clientUuid());
        assertThat(kc.token(null, g.idpClientId(), g.secret())).isEmpty();
        kc.delete(null, g.clientUuid());                       // already gone: fine
    }

    // ---------------------------------------------------------------- fake Keycloak

    private void token(HttpExchange ex) throws IOException {
        Map<String, String> form = form(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String clientId = form.get("client_id");
        if ("yhrm-backend-admin".equals(clientId)) {
            answer(ex, 200, "{\"access_token\":\"admin-token\",\"expires_in\":300}");
            return;
        }
        if (clientId == null || !form.get("client_secret").equals(secrets.get(clientId))) {
            answer(ex, 401, "{\"error\":\"unauthorized_client\"}");
            return;
        }
        String tid = clients.values().stream().filter(c -> c.path("clientId").asString().equals(clientId))
                .findFirst().orElseThrow().path("attributes").path("yhrm_tenant_id").asString();
        try {
            answer(ex, 200, "{\"access_token\":\"" + jwt(key, base + "/realms/yourhrm", clientId, tid)
                    + "\",\"expires_in\":900}");
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    private void admin(HttpExchange ex) throws IOException {
        if (!"Bearer admin-token".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
            answer(ex, 401, "{}");
            return;
        }
        String path = ex.getRequestURI().getPath();
        String rest = path.substring("/admin/realms/yourhrm/clients".length());
        if (ex.getRequestMethod().equals("POST") && rest.isEmpty()) {
            JsonNode body = JSON.readTree(ex.getRequestBody().readAllBytes());
            String uuid = UUID.randomUUID().toString();
            clients.put(uuid, body);
            secrets.put(body.path("clientId").asString(), "secret-" + uuid);
            ex.getResponseHeaders().add("Location", base + path + "/" + uuid);
            answer(ex, 201, "");
        } else if (ex.getRequestMethod().equals("GET") && rest.endsWith("/client-secret")) {
            String uuid = rest.substring(1, rest.indexOf("/client-secret"));
            answer(ex, 200, "{\"type\":\"secret\",\"value\":\"secret-" + uuid + "\"}");
        } else if (ex.getRequestMethod().equals("DELETE")) {
            JsonNode removed = clients.remove(rest.substring(1));
            if (removed != null) {
                secrets.remove(removed.path("clientId").asString());
            }
            answer(ex, removed == null ? 404 : 204, "");
        } else {
            answer(ex, 405, "");
        }
    }

    static String jwt(RSAKey signer, String iss, String azp, String tid) throws Exception {
        JWTClaimsSet.Builder c = new JWTClaimsSet.Builder().issuer(iss).claim("azp", azp)
                .expirationTime(new Date(System.currentTimeMillis() + 600_000)).issueTime(new Date())
                .claim("scope", "profile");
        if (tid != null) {
            c.claim("tid", tid);
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signer.getKeyID()).build(),
                c.build());
        jwt.sign(new RSASSASigner(signer));
        return jwt.serialize();
    }

    private static Map<String, String> form(String body) {
        Map<String, String> m = new HashMap<>();
        for (String kv : body.split("&")) {
            int eq = kv.indexOf('=');
            if (eq > 0) {
                m.put(URLDecoder.decode(kv.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return m;
    }

    private static void answer(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, status == 204 || b.length == 0 ? -1 : b.length);
        if (b.length > 0 && status != 204) {
            ex.getResponseBody().write(b);
        }
        ex.close();
    }
}
