package vn.yourhrm.saas.internal.infra.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withCreatedEntity;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.URI;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.domain.identity.IdentityPolicy;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.NewIdentity;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantRealms;

/** Request shapes of the Keycloak admin-REST adapter against a mock server (no Keycloak needed). */
class KeycloakIdentityProviderTest {

    private static final String KC = "http://kc.test";
    private static final String ADMIN = KC + "/admin/realms/yourhrm";
    private static final UUID TENANT = UUID.fromString("01900000-0000-7000-8000-000000000001");
    private static final UUID USER = UUID.fromString("01900000-0000-7000-8000-0000000000aa");
    private static final UUID DEDICATED_TENANT = UUID.fromString("01900000-0000-7000-8000-000000000002");
    private static final String DEDICATED_REALM = "yhrm-t-acme";
    private static final String DEDICATED_ADMIN = KC + "/admin/realms/" + DEDICATED_REALM;

    private final JsonMapper json = JsonMapper.builder().build();
    private MockRestServiceServer server;
    private KeycloakIdentityProvider kc;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        TenantRealms realms = t -> DEDICATED_TENANT.equals(t) ? Optional.of(DEDICATED_REALM) : Optional.empty();
        kc = new KeycloakIdentityProvider(builder, KC, "yourhrm", "yhrm-backend-admin", "secret", "master",
                "yhrm-realm-admin", "realm-secret", "yourhrm-web", "breached.txt", realms, json);
    }

    /** The service account of {@code realm} gets its client-credentials token (first call of a test). */
    private void token(String realm, String clientId) {
        server.expect(requestTo(KC + "/realms/" + realm + "/protocol/openid-connect/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("grant_type=client_credentials")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("client_id=" + clientId)))
                .andRespond(withSuccess("{\"access_token\":\"t\",\"expires_in\":300}", MediaType.APPLICATION_JSON));
    }

    private void sharedToken() {
        token("yourhrm", "yhrm-backend-admin");
    }

    @Test
    void passwordPolicyUsesKeycloakSyntax() {
        assertThat(KeycloakIdentityProvider.passwordPolicy(IdentityPolicy.defaults(), "breached.txt"))
                .isEqualTo("length(10) and upperCase(1) and lowerCase(1) and digits(1) and passwordHistory(5) "
                        + "and notUsername and notEmail and passwordBlacklist(breached.txt)");
    }

    @Test
    void ensureIdentityCreatesTheUserAndAddsItToTheTenantOrganization() {
        sharedToken();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(ADMIN + "/organizations?q=yhrm_tenant_id")))
                .andRespond(withSuccess("[{\"id\":\"org-1\"}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(ADMIN + "/users?username=acme.nv01&exact=true"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(ADMIN + "/users")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.username").value("acme.nv01"))
                .andExpect(jsonPath("$.attributes.yhrm_login_mode[0]").value("PASSWORD"))
                .andRespond(withCreatedEntity(URI.create(ADMIN + "/users/" + USER)));
        server.expect(requestTo(ADMIN + "/organizations/org-1/members")).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("\"" + USER + "\""))
                .andRespond(withStatus(HttpStatus.CREATED));

        assertThat(kc.ensureIdentity(TENANT, new NewIdentity("acme.nv01", "nv01@acme.example", "NV 01", "vi-VN")))
                .isEqualTo(USER);
        server.verify();
    }

    @Test
    void leaverSwitchesToEmailOtpRemovesThePasswordAndLogsOut() {
        sharedToken();
        server.expect(requestTo(ADMIN + "/users/" + USER)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"" + USER + "\",\"enabled\":true,\"requiredActions\":[\"CONFIGURE_TOTP\"],"
                        + "\"attributes\":{}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(ADMIN + "/users/" + USER)).andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.email").value("me@personal.example"))
                .andExpect(jsonPath("$.attributes.yhrm_login_mode[0]").value("EMAIL_OTP"))
                .andExpect(jsonPath("$.requiredActions").isEmpty())
                .andRespond(withSuccess());
        server.expect(requestTo(ADMIN + "/users/" + USER + "/credentials"))
                .andRespond(withSuccess("[{\"id\":\"c1\",\"type\":\"password\"},{\"id\":\"c2\",\"type\":\"otp\"}]",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(ADMIN + "/users/" + USER + "/credentials/c1")).andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess());
        server.expect(requestTo(ADMIN + "/users/" + USER + "/sessions"))
                .andRespond(withSuccess("[{},{}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(ADMIN + "/users/" + USER + "/logout")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess());

        kc.switchToEmailOtp(USER, "me@personal.example");
        server.verify();
    }

    @Test
    void activationIsKeycloaksExecuteActionsEmailWithALifespan() {
        sharedToken();
        server.expect(requestTo(ADMIN + "/users/" + USER + "/execute-actions-email?lifespan=259200&client_id=yourhrm-web"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(content().json("[\"VERIFY_EMAIL\",\"UPDATE_PASSWORD\"]"))
                .andRespond(withSuccess());
        kc.sendActivation(USER, java.time.Duration.ofHours(72), "vi-VN");
        server.verify();
    }

    @Test
    void sharedTenantPolicyGoesToOrganizationAttributes() {
        sharedToken();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(ADMIN + "/organizations?q=yhrm_tenant_id")))
                .andRespond(withSuccess("[{\"id\":\"org-1\"}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(ADMIN + "/organizations/org-1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"org-1\",\"attributes\":{}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(ADMIN + "/organizations/org-1")).andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.attributes.yhrm_lockout_max_failures[0]")
                        .value(String.valueOf(IdentityPolicy.defaults().lockoutMaxFailures())))
                .andRespond(withSuccess());
        kc.applyPolicy(TENANT, IdentityPolicy.defaults());
        server.verify();
    }

    @Test
    void dedicatedTenantPolicyIsItsOwnRealmsSettingsWithTheRealmAdminClient() {
        token("master", "yhrm-realm-admin");
        server.expect(requestTo(DEDICATED_ADMIN)).andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.passwordPolicy").value(org.hamcrest.Matchers.startsWith("length(10)")))
                .andExpect(jsonPath("$.bruteForceProtected").value(true))
                .andExpect(jsonPath("$.failureFactor").value(IdentityPolicy.defaults().lockoutMaxFailures()))
                .andExpect(jsonPath("$.ssoSessionIdleTimeout").value(IdentityPolicy.defaults().sessionIdleMinutes() * 60))
                .andRespond(withSuccess());
        kc.applyPolicy(DEDICATED_TENANT, IdentityPolicy.defaults());
        server.verify();
    }

    @Test
    void identityCallsActInTheRealmOfTheBoundTenant() throws Exception {
        token("master", "yhrm-realm-admin");
        server.expect(requestTo(DEDICATED_ADMIN + "/users/" + USER + "/sessions"))
                .andRespond(withSuccess("[{}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(DEDICATED_ADMIN + "/users/" + USER + "/logout")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess());
        int ended = TenantContext.callWith(new TenantContext(DEDICATED_TENANT, null, null, "t", null),
                () -> kc.logout(USER));
        assertThat(ended).isEqualTo(1);
        server.verify();
    }

    @Test
    void eventsAreNormalised() {
        assertThat(Set.of(
                KeycloakIdentityProvider.normalise(json.readTree("{\"type\":\"LOGIN_ERROR\",\"error\":\"user_temporarily_disabled\"}")),
                KeycloakIdentityProvider.normalise(json.readTree("{\"type\":\"UPDATE_CREDENTIAL\",\"details\":{\"credential_type\":\"otp\"}}")),
                KeycloakIdentityProvider.normalise(json.readTree("{\"type\":\"LOGIN\"}"))))
                .containsExactlyInAnyOrder("LOCKOUT", "MFA_ENROLLED", "LOGIN");
    }
}
