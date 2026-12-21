package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * D-dev3-15 (BR-SAAS-040/041): Keycloak's first-broker-login step calls {@code POST /internal/keycloak/sso-link}. Only a
 * client-credentials token of {@code yhrm-keycloak-callback} gets in (no user token, no token naming a tenant); the
 * broker alias alone names the tenant; the answer links an existing user or refuses with a reason code.
 */
class KeycloakCallbackIT extends IntegrationTest {

    private static final String URL = "/internal/keycloak/sso-link";

    private static RequestPostProcessor callbackClient(String clientId) {
        return SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j.subject("service-account-" + clientId)
                .claim("azp", clientId).claim("client_id", clientId));
    }

    private static String body(String broker, String claimType, String value, boolean verified) {
        return """
                {"brokerAlias":"%s","claimType":"%s","claimValue":"%s","emailVerified":%s}"""
                .formatted(broker, claimType, value, verified);
    }

    @Test
    void onlyTheCallbackClientAsksAndTheBrokerNamesTheTenant() throws Exception {
        var tenant = FIX.tenant("kc-cb");
        TestUser owner = FIX.owner(tenant);
        UUID adminRole = FIX.role(tenant, "R_KCCB_ADMIN", false, SaasPermissions.IDENTITY_POLICY_VIEW,
                SaasPermissions.IDENTITY_POLICY_UPDATE);
        FIX.assign(owner, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser lan = FIX.user(tenant, "lan@kccb.vn");
        ADMIN.update("update core.user_account set email = login where tenant_id = ?", tenant);
        String res = mvc.perform(post("/api/v1/saas/identity/sso/connections")
                        .with(SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j
                                .subject(owner.identityId().toString()).claim("tenant_id", tenant.toString())
                                .claim("acr", "2").claim("auth_time", Instant.now().getEpochSecond())))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"alias":"gws","preset":"GOOGLE","displayName":"Google","clientId":"g-1",
                                 "clientSecret":"x","matchClaim":"EMAIL","emailDomains":["kccb.vn"],"enabled":true}"""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String broker = JsonPath.read(res, "$.brokerAlias");
        String ok = body(broker, "EMAIL", "lan@kccb.vn", true);

        // no token, a user token, another client, a client token that names a tenant: never in
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(ok))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(URL).with(as(lan)).contentType(MediaType.APPLICATION_JSON).content(ok))
                .andExpect(status().isForbidden());
        mvc.perform(post(URL).with(callbackClient("yhrm-backend-admin")).contentType(MediaType.APPLICATION_JSON)
                .content(ok)).andExpect(status().isForbidden());
        mvc.perform(post(URL).with(SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j
                        .claim("azp", "yhrm-keycloak-callback").claim("client_id", "yhrm-keycloak-callback")
                        .claim("tenant_id", tenant.toString())))
                .contentType(MediaType.APPLICATION_JSON).content(ok)).andExpect(status().isForbidden());

        // the callback client: links the one existing user, refuses the rest with a code and no personal data
        mvc.perform(post(URL).with(callbackClient("yhrm-keycloak-callback")).contentType(MediaType.APPLICATION_JSON)
                        .content(ok))
                .andExpect(status().isOk()).andExpect(jsonPath("$.linked").value(true))
                .andExpect(jsonPath("$.identityId").value(lan.identityId().toString()));
        mvc.perform(post(URL).with(callbackClient("yhrm-keycloak-callback")).contentType(MediaType.APPLICATION_JSON)
                        .content(body(broker, "EMAIL", "nobody@kccb.vn", true)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.linked").value(false))
                .andExpect(jsonPath("$.reason").value("NO_MATCH"));
        mvc.perform(post(URL).with(callbackClient("yhrm-keycloak-callback")).contentType(MediaType.APPLICATION_JSON)
                        .content(body(broker, "EMPLOYEE_CODE", "E001", true)))
                .andExpect(jsonPath("$.reason").value("CLAIM_MISSING"));
        mvc.perform(post(URL).with(callbackClient("yhrm-keycloak-callback")).contentType(MediaType.APPLICATION_JSON)
                        .content(body("t000000000000-nope", "EMAIL", "lan@kccb.vn", true)))
                .andExpect(jsonPath("$.reason").value("UNKNOWN_CONNECTION"));
        mvc.perform(post(URL).with(callbackClient("yhrm-keycloak-callback")).contentType(MediaType.APPLICATION_JSON)
                        .content(body("Bad Alias!", "EMAIL", "lan@kccb.vn", true)))
                .andExpect(jsonPath("$.reason").value("UNKNOWN_CONNECTION"));

        // decided under the broker's tenant: the tenant's identity log has them, without the e-mail
        assertThat(ADMIN.queryForList("""
                select action from saas.identity_action where tenant_id = ?
                   and action in ('SSO_LINKED', 'SSO_LINK_REJECTED') order by occurred_at, id""", String.class, tenant))
                .containsExactly("SSO_LINKED", "SSO_LINK_REJECTED", "SSO_LINK_REJECTED");
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.identity_action where tenant_id = ? and detail::text like '%kccb.vn%'""",
                Integer.class, tenant)).isZero();
    }
}
