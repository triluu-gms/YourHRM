package vn.yourhrm.saas.internal.infra.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import vn.yourhrm.saas.internal.application.tenant.IdentityProvisioning;
import vn.yourhrm.saas.internal.domain.identity.IdentityPolicy;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.IdentityState;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.LoginMode;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.NewIdentity;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SP-8 "admin API automation": the two SaaS Keycloak adapters against a REAL Keycloak (the dev stack, realm
 * {@code yourhrm} configured by {@code infra/docker/keycloak/configure-sp8.py}). Off by default; run with
 * <pre>./gradlew :modules:saas-platform:test --tests '*KeycloakLiveTest' -Dyhrm.keycloak.live=http://localhost:8180</pre>
 * Creates one Organization and one user and removes both; the dedicated-realm test creates and deletes a realm.
 */
@EnabledIfSystemProperty(named = "yhrm.keycloak.live", matches = "https?://.+")
class KeycloakLiveTest {

    private final String url = System.getProperty("yhrm.keycloak.live");
    private final String secret = System.getProperty("yhrm.keycloak.secret", "yhrm_admin_dev");

    /**
     * D-dev4-01: an API client secret generation is a confidential client with a service account; its client
     * credentials give a JWT with the tenant claim, verified against the realm's JWKS; deleting it ends new tokens.
     */
    @Test
    void apiClientsAreKeycloakConfidentialClients() {
        KeycloakApiClientIdentity keycloak = new KeycloakApiClientIdentity(RestClient.builder(), url, "yourhrm",
                "yourhrm", "yhrm-backend-admin", secret, "master", "", "", "", tenant -> Optional.empty(),
                JsonMapper.builder().build());
        UUID tenant = UUID.randomUUID();
        String publicId = "yhc_" + tenant.toString().replace("-", "").substring(0, 24);
        var g = keycloak.register(tenant, publicId, "live test", Duration.ofMinutes(15));
        try {
            assertThat(g.idpClientId()).startsWith(publicId + "-");
            assertThat(g.secret()).isNotBlank();
            var token = keycloak.token(null, g.idpClientId(), g.secret()).orElseThrow();
            assertThat(token.expiresInSeconds()).isEqualTo(900);
            var v = keycloak.verify(token.token()).orElseThrow();
            assertThat(v.idpClientId()).isEqualTo(g.idpClientId());
            assertThat(v.tenantId()).isEqualTo(tenant);
            assertThat(keycloak.token(null, g.idpClientId(), "wrong")).isEmpty();
            assertThat(keycloak.verify(token.token().substring(0, token.token().length() - 4) + "AAAA")).isEmpty();
            JsonNode claims = JsonMapper.builder().build().readTree(new String(java.util.Base64.getUrlDecoder()
                    .decode(token.token().split("\\.")[1]), StandardCharsets.UTF_8));
            assertThat(claims.has("realm_access")).as("no roles in an API client token (ADR-0005 §3)").isFalse();
        } finally {
            keycloak.delete(g.realm(), g.clientUuid());
        }
        assertThat(keycloak.token(null, g.idpClientId(), g.secret())).isEmpty();
        keycloak.delete(g.realm(), g.clientUuid());          // already gone: fine
    }

    @Test
    void provisioningAndIdentityAdministrationWorkOnARealKeycloak() {
        KeycloakIdentityProvisioning provisioning = new KeycloakIdentityProvisioning(RestClient.builder(), url,
                "yourhrm", "yourhrm", "yhrm-backend-admin", secret, "yourhrm-web");
        KeycloakIdentityProvider idp = new KeycloakIdentityProvider(url, "yourhrm", "yhrm-backend-admin", secret,
                "master", "", "", "yourhrm-web", "", tenant -> Optional.empty(), Duration.ofSeconds(10),
                JsonMapper.builder().build());

        UUID tenant = UUID.randomUUID();
        String suffix = tenant.toString().substring(0, 8);
        String org = provisioning.createOrganization(null, tenant, "sp8-" + suffix, "SP-8 live " + suffix);
        UUID user = null;
        try {
            user = idp.ensureIdentity(tenant, new NewIdentity("sp8.live." + suffix, "sp8.live." + suffix
                    + "@demo.local", "SP8 Live", "vi-VN"));
            assertThat(idp.ensureIdentity(tenant, new NewIdentity("sp8.live." + suffix, "sp8.live." + suffix
                    + "@demo.local", "SP8 Live", "vi-VN"))).isEqualTo(user);           // idempotent

            idp.setMfaRequired(user, true);
            IdentityState s = idp.state(user).orElseThrow();
            assertThat(s.mfaRequired()).as("yhrm_mfa_required kept by Keycloak (unmanaged attributes)").isTrue();
            assertThat(s.loginMode()).isEqualTo(LoginMode.PASSWORD);

            idp.switchToEmailOtp(user, "sp8.personal." + suffix + "@mail.test");
            s = idp.state(user).orElseThrow();
            assertThat(s.loginMode()).isEqualTo(LoginMode.EMAIL_OTP);
            assertThat(s.hasPassword()).isFalse();

            assertThat(idp.sessions(user)).isEmpty();
            assertThat(idp.logout(user)).isZero();
            assertThat(idp.endSession(user, "not-a-session")).isFalse();

            idp.applyPolicy(tenant, IdentityPolicy.defaults());     // policy as Organization attributes
            assertThat(idp.logoutTenant(tenant)).isEqualTo(1);
        } finally {
            if (user != null) {
                provisioning.removeUser(null, user);
            }
            provisioning.deleteOrganization(null, org);
        }
    }

    /**
     * Purge of a SHARED tenant: its Organization and the accounts that belong to it only are deleted; a member of
     * another tenant's Organization keeps the account. Again = nothing left (empty).
     */
    @Test
    void thePurgeDeletesASharedTenantsOrganizationAndItsOwnUsers() {
        KeycloakIdentityProvisioning provisioning = new KeycloakIdentityProvisioning(RestClient.builder(), url,
                "yourhrm", "yourhrm", "yhrm-backend-admin", secret, "yourhrm-web");
        UUID tenant = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        String suffix = tenant.toString().substring(0, 8);
        String org = provisioning.createOrganization(null, tenant, "sp8p-" + suffix, "SP-8 purge " + suffix);
        String otherOrg = provisioning.createOrganization(null, other, "sp8o-" + suffix, "SP-8 other " + suffix);
        UUID owner = null;
        UUID both = null;
        try {
            owner = provisioning.inviteOwner(null, org, "sp8p." + suffix + "@demo.local", "Owner", "vi");
            both = provisioning.inviteOwner(null, otherOrg, "sp8o." + suffix + "@demo.local", "Both", "vi");
            KeycloakIdentityProvider idp = new KeycloakIdentityProvider(url, "yourhrm", "yhrm-backend-admin", secret,
                    "master", "", "", "yourhrm-web", "", t -> Optional.empty(), Duration.ofSeconds(10),
                    JsonMapper.builder().build());
            assertThat(idp.ensureIdentity(tenant, new NewIdentity("sp8o." + suffix + "@demo.local",
                    "sp8o." + suffix + "@demo.local", "Both", "vi-VN"))).isEqualTo(both);   // joins org as well
            // D-dev2-19: an existing identity joins another Organization; twice is harmless
            provisioning.addOrganizationMember(null, org, both);
            provisioning.addOrganizationMember(null, org, both);

            // TERMINATING closes the tenant's own accounts (marked), a member of another tenant stays open, a leaver
            // disabled before stays disabled when the tenant comes back; ACTIVE opens only what it closed
            UUID leaver = idp.ensureIdentity(tenant, new NewIdentity("sp8l." + suffix + "@demo.local",
                    "sp8l." + suffix + "@demo.local", "Leaver", "vi-VN"));
            idp.setEnabled(leaver, false);
            IdentityProvisioning.OrganizationAccess closed = provisioning.setOrganizationSignIn(null, tenant, false)
                    .orElseThrow();
            assertThat(closed.changed()).isEqualTo(1);
            assertThat(closed.skipped()).isEqualTo(1);
            assertThat(user(owner).path("enabled").asBoolean()).isFalse();
            assertThat(user(owner).path("attributes").path("yhrm_closed_by_tenant").get(0).asString())
                    .isEqualTo(tenant.toString());
            assertThat(user(owner).path("firstName").asString()).isEqualTo("Owner");   // nothing else lost
            assertThat(user(both).path("enabled").asBoolean()).isTrue();
            assertThat(provisioning.setOrganizationSignIn(null, tenant, false).orElseThrow().changed()).isZero();
            assertThat(provisioning.setOrganizationSignIn(null, tenant, true).orElseThrow().changed()).isEqualTo(1);
            assertThat(user(owner).path("enabled").asBoolean()).isTrue();
            assertThat(user(owner).path("attributes").has("yhrm_closed_by_tenant")).isFalse();
            assertThat(user(leaver).path("enabled").asBoolean()).isFalse();

            IdentityProvisioning.OrganizationPurge done = provisioning.purgeOrganization(null, tenant).orElseThrow();
            assertThat(done.organizationId()).isEqualTo(org);
            assertThat(done.usersDeleted()).isEqualTo(2);
            assertThat(done.usersKept()).isEqualTo(1);
            assertThat(provisioning.purgeOrganization(null, tenant)).isEmpty();
            assertThat(provisioning.setupComplete(null, both)).isFalse();           // still there
            UUID gone = owner;
            assertThatThrownBy(() -> provisioning.setupComplete(null, gone)).hasMessageContaining("404");
            owner = null;
        } finally {
            if (owner != null) {
                provisioning.removeUser(null, owner);
            }
            if (both != null) {
                provisioning.removeUser(null, both);
            }
            provisioning.purgeOrganization(null, tenant);
            provisioning.deleteOrganization(null, otherOrg);
        }
    }

    /**
     * D-dev3-14 / D-dev2-19: a person in two tenants' Organizations. With scope {@code organization:<alias>} (what the
     * BFF asks for) the token names exactly that Organization and its tenant id (the claim TenantContextFilter reads);
     * {@code organization:*} names both, which the filter refuses (organization-ambiguous). Needs configure-sp8.mjs
     * (the mapper with attributes, as JSON) and direct grants on yourhrm-web (dev).
     */
    @Test
    void aMemberOfTwoOrganizationsGetsTheChosenOneInTheToken() {
        KeycloakIdentityProvisioning provisioning = new KeycloakIdentityProvisioning(RestClient.builder(), url,
                "yourhrm", "yourhrm", "yhrm-backend-admin", secret, "yourhrm-web");
        KeycloakIdentityProvider idp = new KeycloakIdentityProvider(url, "yourhrm", "yhrm-backend-admin", secret,
                "master", "", "", "yourhrm-web", "", t -> Optional.empty(), Duration.ofSeconds(10),
                JsonMapper.builder().build());
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        String suffix = a.toString().substring(0, 8);
        String orgA = provisioning.createOrganization(null, a, "sp8a-" + suffix, "SP-8 org A " + suffix);
        String orgB = provisioning.createOrganization(null, b, "sp8b-" + suffix, "SP-8 org B " + suffix);
        UUID user = null;
        try {
            String login = "sp8m." + suffix + "@demo.local";
            user = idp.ensureIdentity(a, new NewIdentity(login, login, "Two Orgs", "vi-VN"));
            provisioning.addOrganizationMember(null, orgB, user);
            String password = "Sp8-" + UUID.randomUUID();
            ObjectNode cred = JsonMapper.builder().build().createObjectNode()
                    .put("type", "password").put("value", password).put("temporary", false);
            RestClient.create().put().uri(url + "/admin/realms/yourhrm/users/" + user + "/reset-password")
                    .header("Authorization", "Bearer " + adminToken()).contentType(MediaType.APPLICATION_JSON)
                    .body(cred.toString()).retrieve().toBodilessEntity();
            RestClient.create().put().uri(url + "/admin/realms/yourhrm/users/" + user)
                    .header("Authorization", "Bearer " + adminToken()).contentType(MediaType.APPLICATION_JSON)
                    .body(JsonMapper.builder().build().createObjectNode().put("username", login).put("email", login)
                            .put("firstName", "Two").put("lastName", "Orgs").put("emailVerified", true)
                            .set("requiredActions", JsonMapper.builder().build().createArrayNode()).toString())
                    .retrieve().toBodilessEntity();

            JsonNode chosen = organizationClaim(login, password, "openid organization:sp8b-" + suffix);
            assertThat(chosen.propertyNames()).containsExactly("sp8b-" + suffix);
            assertThat(chosen.path("sp8b-" + suffix).path("yhrm_tenant_id").get(0).asString()).isEqualTo(b.toString());
            assertThat(chosen.path("sp8b-" + suffix).path("id").asString()).isEqualTo(orgB);

            JsonNode both = organizationClaim(login, password, "openid organization:*");
            assertThat(both.propertyNames()).containsExactlyInAnyOrder("sp8a-" + suffix, "sp8b-" + suffix);
        } finally {
            if (user != null) {
                provisioning.removeUser(null, user);
            }
            provisioning.deleteOrganization(null, orgA);
            provisioning.deleteOrganization(null, orgB);
        }
    }

    private JsonNode organizationClaim(String username, String password, String scope) {
        org.springframework.util.LinkedMultiValueMap<String, String> form = new org.springframework.util.LinkedMultiValueMap<>();
        form.add("grant_type", "password");
        form.add("client_id", "yourhrm-web");
        form.add("username", username);
        form.add("password", password);
        form.add("scope", scope);
        String token = RestClient.create().post().uri(url + "/realms/yourhrm/protocol/openid-connect/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve()
                .body(JsonNode.class).path("access_token").asString();
        byte[] payload = java.util.Base64.getUrlDecoder().decode(token.split("\\.")[1]);
        return JsonMapper.builder().build().readTree(new String(payload, StandardCharsets.UTF_8)).path("organization");
    }

    /**
     * SP-8 decision c: a DEDICATED tenant's own realm, copied from {@code yourhrm} by the master-realm client
     * {@code yhrm-realm-admin} (made by {@code configure-sp8.mjs}); the tenant policy lands in that realm's settings
     * and an owner can be invited there. The realm is deleted at the end.
     */
    @Test
    void aDedicatedTenantGetsItsOwnRealmWithItsOwnPolicy() throws Exception {
        String realmSecret = System.getProperty("yhrm.keycloak.realm-admin-secret", "yhrm_realm_admin_dev");
        JsonMapper json = JsonMapper.builder().build();
        KeycloakIdentityProvisioning provisioning = new KeycloakIdentityProvisioning(RestClient.builder(), url,
                "yourhrm", "yourhrm", "yhrm-backend-admin", secret, "yourhrm-web",
                KeycloakIdentityProvisioning.DEFAULT_ORG_DOMAIN_SUFFIX, "master", "yhrm-realm-admin", realmSecret, "",
                json);
        UUID tenant = UUID.randomUUID();
        String slug = "sp8c-" + tenant.toString().substring(0, 8);
        String realm = provisioning.dedicatedRealmName(slug);
        KeycloakIdentityProvider idp = new KeycloakIdentityProvider(url, "yourhrm", "yhrm-backend-admin", secret,
                "master", "yhrm-realm-admin", realmSecret, "yourhrm-web", "",
                t -> t.equals(tenant) ? Optional.of(realm) : Optional.empty(), Duration.ofSeconds(10), json);

        provisioning.createRealm(tenant, realm, "SP-8 c " + slug);
        try {
            String org = provisioning.createOrganization(realm, tenant, slug, "SP-8 c " + slug);
            UUID owner = provisioning.inviteOwner(realm, org, slug + "@demo.local", "Owner", "vi");
            assertThat(provisioning.setupComplete(realm, owner)).isFalse();

            IdentityPolicy strict = IdentityPolicy.defaults();
            idp.applyPolicy(tenant, strict);
            JsonNode rep = RestClient.create().get().uri(url + "/admin/realms/" + realm)
                    .header("Authorization", "Bearer " + masterToken(realmSecret)).retrieve().body(JsonNode.class);
            assertThat(rep.path("passwordPolicy").asString())
                    .isEqualTo(KeycloakIdentityProvider.passwordPolicy(strict, ""));
            assertThat(rep.path("failureFactor").asInt()).isEqualTo(strict.lockoutMaxFailures());
            assertThat(rep.path("browserFlow").asString()).as("the SP-8 login flow is copied").isEqualTo("yhrm browser");

            UUID user = TenantContext.callWith(new TenantContext(tenant, null, null, "live", null),
                    () -> idp.ensureIdentity(tenant, new NewIdentity("nv01", "nv01@demo.local", "NV 01", "vi-VN")));
            IdentityState s = TenantContext.callWith(new TenantContext(tenant, null, null, "live", null),
                    () -> idp.state(user).orElseThrow());
            assertThat(s.loginMode()).isEqualTo(LoginMode.PASSWORD);
            assertThat(idp.logoutTenant(tenant)).isEqualTo(2);

            // TERMINATING closes the realm for sign-in (Keycloak issues no token), ACTIVE opens it again
            assertThat(provisioning.realmEnabled(realm)).contains(true);
            assertThat(provisioning.setRealmEnabled(realm, false)).isTrue();
            assertThat(provisioning.realmEnabled(realm)).contains(false);
            String closed = RestClient.create().post().uri(url + "/realms/" + realm
                            + "/protocol/openid-connect/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body("grant_type=password&client_id=yourhrm-web&username=" + slug + "%40demo.local&password=x")
                    .exchange((rq, rs) -> rs.getStatusCode().value() + " "
                            + new String(rs.getBody().readAllBytes(), StandardCharsets.UTF_8));
            assertThat(closed).startsWith("403").contains("Realm not enabled");
            assertThat(provisioning.setRealmEnabled(realm, true)).isTrue();
            assertThat(provisioning.realmEnabled(realm)).contains(true);

            // the purge deletes the realm (and every user, session and the Organization in it); again = no-op
            provisioning.deleteRealm(realm);
            assertThat(provisioning.realmEnabled(realm)).isEmpty();
            assertThat(provisioning.setRealmEnabled(realm, false)).isFalse();
            Integer gone = RestClient.create().get().uri(url + "/realms/" + realm)
                    .exchange((rq, rs) -> rs.getStatusCode().value());
            assertThat(gone).isEqualTo(404);
            provisioning.deleteRealm(realm);
        } finally {
            provisioning.deleteRealm(realm);
        }
    }

    /**
     * The realm-template sync: a new dedicated realm carries the template's fingerprint; a realm that drifted (theme,
     * flow binding, a protocol mapper) is brought back to the template, while its own policy and {@code tenant_id}
     * claim stay; the old flow copy is deleted, and a second sync reuses the bound flow.
     */
    @Test
    void theRealmSyncBringsADriftedDedicatedRealmBackToTheTemplate() throws Exception {
        String realmSecret = System.getProperty("yhrm.keycloak.realm-admin-secret", "yhrm_realm_admin_dev");
        JsonMapper json = JsonMapper.builder().build();
        KeycloakIdentityProvisioning provisioning = new KeycloakIdentityProvisioning(RestClient.builder(), url,
                "yourhrm", "yourhrm", "yhrm-backend-admin", secret, "yourhrm-web",
                KeycloakIdentityProvisioning.DEFAULT_ORG_DOMAIN_SUFFIX, "master", "yhrm-realm-admin", realmSecret, "",
                json);
        KeycloakRealmTemplateSync sync = provisioning.templateSync();
        UUID tenant = UUID.randomUUID();
        String realm = provisioning.dedicatedRealmName("sp8s-" + tenant.toString().substring(0, 8));
        KeycloakIdentityProvider idp = new KeycloakIdentityProvider(url, "yourhrm", "yhrm-backend-admin", secret,
                "master", "yhrm-realm-admin", realmSecret, "yourhrm-web", "",
                t -> t.equals(tenant) ? Optional.of(realm) : Optional.empty(), Duration.ofSeconds(10), json);

        String template = sync.templateFingerprint();
        assertThat(sync.templateFingerprint()).as("the fingerprint is stable").isEqualTo(template);
        provisioning.createRealm(tenant, realm, "SP-8 sync");
        try {
            assertThat(sync.state(realm).appliedFingerprint()).as("a new realm is on the template").isEqualTo(template);
            IdentityPolicy policy = IdentityPolicy.defaults();
            idp.applyPolicy(tenant, policy);

            // drift: another theme, the built-in browser flow, a changed mapper
            String token = masterToken(realmSecret);
            RestClient rc = RestClient.create();
            ObjectNode rep = (ObjectNode) rc.get().uri(url + "/admin/realms/" + realm)
                    .header("Authorization", "Bearer " + token).retrieve().body(JsonNode.class);
            rep.put("loginTheme", "keycloak");
            rep.put("browserFlow", "browser");
            ((ObjectNode) rep.get("attributes")).put(KeycloakRealmTemplateSync.FINGERPRINT_ATTRIBUTE, "old");
            rc.put().uri(url + "/admin/realms/" + realm).header("Authorization", "Bearer " + token)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(json.writeValueAsString(rep))
                    .retrieve().toBodilessEntity();
            assertThat(sync.state(realm).appliedFingerprint()).isEqualTo("old");

            assertThat(sync.apply(realm)).isEqualTo(template);
            JsonNode after = rc.get().uri(url + "/admin/realms/" + realm).header("Authorization", "Bearer " + token)
                    .retrieve().body(JsonNode.class);
            JsonNode shared = rc.get().uri(url + "/admin/realms/yourhrm").header("Authorization", "Bearer "
                    + adminToken()).retrieve().body(JsonNode.class);
            assertThat(after.path("loginTheme").asString()).isEqualTo(shared.path("loginTheme").asString());
            assertThat(after.path("browserFlow").asString()).startsWith(shared.path("browserFlow").asString() + " ~");
            assertThat(after.path("passwordPolicy").asString()).as("the tenant's policy stays")
                    .isEqualTo(KeycloakIdentityProvider.passwordPolicy(policy, ""));
            assertThat(after.path("attributes").path(KeycloakRealmTemplateSync.FINGERPRINT_ATTRIBUTE).asString())
                    .isEqualTo(template);
            assertThat(executions(rc, token, realm, after.path("browserFlow").asString()))
                    .as("the copied flow has the template's executions")
                    .isEqualTo(executions(rc, adminToken(), "yourhrm", shared.path("browserFlow").asString()));
            List<String> flows = new java.util.ArrayList<>();
            rc.get().uri(url + "/admin/realms/" + realm + "/authentication/flows").header("Authorization",
                    "Bearer " + token).retrieve().body(JsonNode.class).forEach(f -> flows.add(f.path("alias").asString()));
            assertThat(flows).as("the creation-time copy is gone").doesNotContain(shared.path("browserFlow").asString());
            JsonNode web = rc.get().uri(url + "/admin/realms/" + realm + "/clients?clientId=yourhrm-web")
                    .header("Authorization", "Bearer " + token).retrieve().body(JsonNode.class).get(0);
            List<String> tenantClaims = new java.util.ArrayList<>();
            web.path("protocolMappers").forEach(m -> {
                if ("tenant_id".equals(m.path("config").path("claim.name").asString())) {
                    tenantClaims.add(m.path("config").path("claim.value").asString());
                }
            });
            assertThat(tenantClaims).as("the tenant claim stays").containsExactly(tenant.toString());

            assertThat(sync.apply(realm)).as("a second sync reuses the bound flow").isEqualTo(template);
        } finally {
            provisioning.deleteRealm(realm);
        }
    }

    /** The executions of {@code flow} as provider / requirement / level, subflow names without the copy suffix. */
    private List<String> executions(RestClient rc, String token, String realm, String flow) {
        List<String> out = new java.util.ArrayList<>();
        rc.get().uri(url + "/admin/realms/" + realm + "/authentication/flows/{f}/executions", flow)
                .header("Authorization", "Bearer " + token).retrieve().body(JsonNode.class).forEach(e -> {
                    String name = e.path("authenticationFlow").asBoolean() ? e.path("displayName").asString()
                            .replaceAll(" ~[0-9a-f]{8}$", "") : e.path("providerId").asString();
                    out.add(e.path("level").asInt() + ":" + name + ":" + e.path("requirement").asString());
                });
        return out;
    }

    private String adminToken() {
        org.springframework.util.LinkedMultiValueMap<String, String> form = new org.springframework.util.LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", "yhrm-backend-admin");
        form.add("client_secret", secret);
        return RestClient.create().post().uri(url + "/realms/yourhrm/protocol/openid-connect/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve()
                .body(JsonNode.class).path("access_token").asString();
    }

    /** A user of the shared realm, read with the backend's admin client. */
    private JsonNode user(UUID id) {
        org.springframework.util.LinkedMultiValueMap<String, String> form = new org.springframework.util.LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", "yhrm-backend-admin");
        form.add("client_secret", secret);
        String token = RestClient.create().post().uri(url + "/realms/yourhrm/protocol/openid-connect/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve()
                .body(JsonNode.class).path("access_token").asString();
        return RestClient.create().get().uri(url + "/admin/realms/yourhrm/users/" + id)
                .header("Authorization", "Bearer " + token).retrieve().body(JsonNode.class);
    }

    private String masterToken(String realmSecret) {
        org.springframework.util.LinkedMultiValueMap<String, String> form = new org.springframework.util.LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", "yhrm-realm-admin");
        form.add("client_secret", realmSecret);
        return RestClient.create().post().uri(url + "/realms/master/protocol/openid-connect/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve()
                .body(JsonNode.class).path("access_token").asString();
    }
}
