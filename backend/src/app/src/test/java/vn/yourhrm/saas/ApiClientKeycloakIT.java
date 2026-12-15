package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.integration.ApiClientIdentity;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * API clients held in Keycloak (BR-SAAS-056, PM decision D-dev4-01), with a fake {@link ApiClientIdentity} standing
 * in for Keycloak: no secret or hash is stored in {@code saas}; API keys and the token endpoint are exchanged for a
 * Keycloak token; a revoked client's still-signed token is refused at once; rotation keeps the previous secret for the
 * grace window (D-dev4-02) unless immediate; a token whose tenant claim is not its client's tenant is refused.
 */
class ApiClientKeycloakIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    /** Keycloak stand-in: clients by Keycloak clientId, tokens it issued (signature check = lookup). */
    static class FakeKeycloak implements ApiClientIdentity {
        record Kc(String uuid, UUID tenant, String secret) {
        }

        final Map<String, Kc> clients = new ConcurrentHashMap<>();
        final Map<String, Verified> issued = new ConcurrentHashMap<>();
        final AtomicInteger n = new AtomicInteger();

        @Override
        public Generation register(UUID tenantId, String publicClientId, String name, Duration tokenTtl) {
            String idp = publicClientId + "-" + n.incrementAndGet();
            String uuid = UUID.randomUUID().toString();
            clients.put(idp, new Kc(uuid, tenantId, "kc-secret-" + n.get()));
            return new Generation(null, uuid, idp, "kc-secret-" + n.get());
        }

        @Override
        public void delete(String realm, String clientUuid) {
            clients.values().removeIf(c -> c.uuid().equals(clientUuid));
        }

        @Override
        public Optional<AccessToken> token(String realm, String idpClientId, String secret) {
            Kc c = clients.get(idpClientId);
            if (c == null || !c.secret().equals(secret)) {
                return Optional.empty();
            }
            return Optional.of(new AccessToken(sign(idpClientId, c.tenant()), 900));
        }

        String sign(String idpClientId, UUID tenant) {
            String jwt = "eyJhbGciOiJSUzI1NiJ9." + Base64.getUrlEncoder().withoutPadding().encodeToString(
                    (idpClientId + "|" + tenant + "|" + n.incrementAndGet()).getBytes(StandardCharsets.UTF_8)) + ".sig";
            issued.put(jwt, new Verified(idpClientId, tenant, Instant.now().plusSeconds(900), Set.of("profile")));
            return jwt;
        }

        @Override
        public Optional<Verified> verify(String jwt) {
            return Optional.ofNullable(issued.get(jwt));
        }
    }

    @TestConfiguration
    static class Keycloak {
        @Bean
        @Primary
        FakeKeycloak fakeKeycloak() {
            return new FakeKeycloak();
        }
    }

    @Autowired
    FakeKeycloak keycloak;

    record World(UUID tenant, TestUser admin) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        OrgUnit u = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        PPL.employee(tenant, le, u, "Nguyễn Thị", "Ánh", LocalDate.of(2025, 1, 6));
        TestUser admin = PPL.userWith(tenant, "TENANT", List.of(), SaasPermissions.API_CLIENT_VIEW,
                SaasPermissions.API_CLIENT_UPDATE);
        return new World(tenant, admin);
    }

    String create(TestUser admin, String kind) throws Exception {
        return mvc.perform(post("/api/v1/saas/api-clients").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"ERP\",\"kind\":\"" + kind + "\",\"scopes\":[\"employees:read\"]}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }

    ResultActions call(String credential) throws Exception {
        return mvc.perform(get("/api/public/v1/employees").header("Authorization", "Bearer " + credential));
    }

    ResultActions token(String clientId, String secret) throws Exception {
        return mvc.perform(post("/api/public/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("grant_type", "client_credentials").param("client_id", clientId)
                .param("client_secret", secret));
    }

    @Test
    void apiKeysAreKeycloakClientsWithoutAnySecretInSaas() throws Exception {
        World w = world("kc-key");
        String body = create(w.admin(), "API_KEY");
        String key = JsonPath.read(body, "$.apiKey");
        String id = JsonPath.read(body, "$.client.client.id");
        Map<String, Object> row = ADMIN.queryForMap("select credential_provider, secret_bidx, secret_last4,"
                + " idp_client_id from saas.api_client where id = ?::uuid", id);
        assertThat(row.get("credential_provider")).isEqualTo("KEYCLOAK");
        assertThat(row.get("secret_bidx")).as("no secret hash in saas (D-dev4-01)").isNull();
        assertThat(row.get("secret_last4")).isNull();
        assertThat(keycloak.clients).containsKey((String) row.get("idp_client_id"));

        call(key).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1));
        call(key.substring(0, key.length() - 1) + "x").andExpect(status().isUnauthorized());

        // revocation is immediate: the client's still-valid token is refused at once
        String jwt = keycloak.issued.keySet().iterator().next();
        call(jwt).andExpect(status().isOk());
        mvc.perform(post("/api/v1/saas/api-clients/" + id + "/revoke").with(as(w.admin()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"leaked\"}"))
                .andExpect(status().isOk());
        call(jwt).andExpect(status().isUnauthorized());
        call(key).andExpect(status().isUnauthorized());
        assertThat(keycloak.clients).isEmpty();
    }

    @Test
    void oauthTokensRotationGraceAndTenantClaim() throws Exception {
        World w = world("kc-oauth");
        String body = create(w.admin(), "OAUTH_CLIENT");
        String clientId = JsonPath.read(body, "$.clientId");
        String secret = JsonPath.read(body, "$.secret");
        String id = JsonPath.read(body, "$.client.client.id");

        token(clientId, "wrong").andExpect(status().isUnauthorized());
        String t1 = JsonPath.read(token(clientId, secret).andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("employees:read"))
                .andReturn().getResponse().getContentAsString(), "$.accessToken");
        call(t1).andExpect(status().isOk());

        // rotation with grace: both secrets work for the window
        String rotated = mvc.perform(post("/api/v1/saas/api-clients/" + id + "/rotate").with(as(w.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"immediate\":false}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String secret2 = JsonPath.read(rotated, "$.secret");
        assertThat(secret2).isNotEqualTo(secret);
        token(clientId, secret).andExpect(status().isOk());
        token(clientId, secret2).andExpect(status().isOk());
        call(t1).andExpect(status().isOk());
        // after the window the previous generation is refused
        ADMIN.update("update saas.api_client set previous_valid_until = now() - interval '1 second' where id = ?::uuid",
                id);
        evictStatus(w);
        token(clientId, secret).andExpect(status().isUnauthorized());
        call(t1).andExpect(status().isUnauthorized());

        // immediate rotation: the current secret stops at once
        String rotated2 = mvc.perform(post("/api/v1/saas/api-clients/" + id + "/rotate").with(as(w.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"immediate\":true}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        token(clientId, secret2).andExpect(status().isUnauthorized());
        token(clientId, JsonPath.read(rotated2, "$.secret")).andExpect(status().isOk());
        assertThat(keycloak.clients).hasSize(1);

        // a token whose tenant claim is another tenant's is refused (tid must match the client's tenant)
        String idp = ADMIN.queryForObject("select idp_client_id from saas.api_client where id = ?::uuid",
                String.class, id);
        call(keycloak.sign(idp, UUID.randomUUID())).andExpect(status().isUnauthorized());
        call(keycloak.sign(idp, w.tenant())).andExpect(status().isOk());
        // a Keycloak token of a client YourHRM does not know is refused
        call(keycloak.sign("someone-else", w.tenant())).andExpect(status().isUnauthorized());
    }

    @Autowired
    vn.yourhrm.saas.internal.application.integration.ApiClientStatusCache statusCache;

    private void evictStatus(World w) {
        statusCache.evict(w.tenant());
    }
}
