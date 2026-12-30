package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.identity.SsoJitLinkService;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection;
import vn.yourhrm.saas.internal.infra.identity.InMemoryIdentityProvider;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Tenant SSO (BR-SAAS-040/041) against the in-memory identity provider: connections are validated, stored without the
 * secret and pushed to Keycloak as brokers with claim mappers and the JIT-link flow (step-up required); "SSO only"
 * per role marks the role holders (never the owner by default), needs a working connection, and keeps it.
 */
class SsoIT extends IntegrationTest {

    static final String CERT = "MIIDFzCCAf+gAwIBAgIURgIBqAAxTmi0XFNJAQkVZ/0zRBcwDQYJKoZIhvcNAQELBQAwGzEZMBcGA1UEAwwQaWRwLnRlc3QuaW52YWxpZDAeFw0yNjEyMTUxMjQ5NTdaFw0zNjEyMTIxMjQ5NTdaMBsxGTAXBgNVBAMMEGlkcC50ZXN0LmludmFsaWQwggEiMA0GCSqGSIb3DQEBAQUAA4IBDwAwggEKAoIBAQCr4VytK/VF3RF4SNiy1sf14cOfScm8LkwBH1vjVYgGaBcV9Yg87ThCOtk6POx4FDx1H8jyOhVgQuV54GuyKoFNE9v65kYAkdWxEwmehqa+rMxDWd2xl0YkWDFm0sPUOAabQGC8y8xcA5uaxZhL/qwaABbsAjSah5eXZ+L2sxTh7+s67J0fPEEr9toLxq3Qcyv5LN8itdcV2FQ5kpiB9xEtpCCZtNPEkoBZkhjCAD+lxIIHHNP0SGG+1VGuh02Qp96Kg0NdLGkOlB6G38nnbH7LlX04SbkNI2k4kCPOEh5gRAE88KBBht0cKbMX9qhcmXdt62S37hNf9vIvOfT6767pAgMBAAGjUzBRMB0GA1UdDgQWBBQeU0uI+6oedUAxNUP7C4vc/RyrMzAfBgNVHSMEGDAWgBQeU0uI+6oedUAxNUP7C4vc/RyrMzAPBgNVHRMBAf8EBTADAQH/MA0GCSqGSIb3DQEBCwUAA4IBAQAKfRjW6J9yJx++Wg9B4n/q09iu0+okKppo7MAJB4nRKoerzkwadUO6LjX2bNekSOhzSkMqRnON96voFkBXiKHFeUYSYIiCez7OlslaUHRs3W86PIuvFo6/O6zoj9y8Eb5yFf5DRo+rg0b1FKQZgq7gmM1d1UmZXA1JXzpZnbjszCkTPLyZeyySH2THeAwW6KpSf6O3bPNQw+eLe6gHVjfB8W8uNPAWSQ1E55krr67FgMvqslyyTiHhX4OsShX8c3kGCHBamw3L2GMAumO3Hl5S8JazLUF3JRgSZ7VqQAh/Ouoh5dX2YARE5AApN2KFEFRhiAu3N/eYvLv+LTs79Wzq";

    @Autowired
    InMemoryIdentityProvider idp;

    @Autowired
    vn.yourhrm.saas.internal.application.bus.OutboxRelay relay;

    @Autowired
    vn.yourhrm.saas.internal.application.bus.DeliveryWorker worker;

    @Autowired
    vn.yourhrm.saas.internal.application.identity.SsoService ssoService;

    @Autowired
    vn.yourhrm.saas.internal.application.identity.SsoJitLinkService jit;

    /** Step-up token of a sign-in that came through the broker {@code broker} (Keycloak claim identity_provider). */
    private static RequestPostProcessor viaBroker(TestUser user, String broker) {
        return SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j.subject(user.identityId().toString())
                .claim("tenant_id", user.tenantId().toString()).claim("acr", "2")
                .claim("auth_time", Instant.now().getEpochSecond()).claim("identity_provider", broker));
    }

    private static RequestPostProcessor stepUp(TestUser user) {
        return SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j.subject(user.identityId().toString())
                .claim("tenant_id", user.tenantId().toString()).claim("acr", "2")
                .claim("auth_time", Instant.now().getEpochSecond()));
    }

    @Test
    void connectionsBrokersAndSsoOnlyGroups() throws Exception {
        UUID tenant = FIX.tenant("sso");
        TestUser owner = FIX.owner(tenant);
        UUID adminRole = FIX.role(tenant, "R_SSO_ADMIN", false, SaasPermissions.IDENTITY_POLICY_VIEW,
                SaasPermissions.IDENTITY_POLICY_UPDATE);
        FIX.assign(owner, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser clerk = FIX.user(tenant, "clerk@sso.local");
        UUID staff = FIX.role(tenant, "R_SSO_STAFF", false, "core.legal_entity.view");
        FIX.assign(clerk, staff, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(owner, staff, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        idp.member(tenant, owner.identityId());
        idp.member(tenant, clerk.identityId());

        String entra = """
                {"alias":"m365","preset":"ENTRA","displayName":"Microsoft 365","clientId":"app-1",
                 "clientSecret":"s3cr3t","entraTenant":"11111111-2222-3333-4444-555555555555",
                 "matchClaim":"UPN","claimName":"upn","emailDomains":["acme.vn"],"enabled":true}""";
        // step-up needed
        mvc.perform(post("/api/v1/saas/identity/sso/connections").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(entra))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));
        // validation
        mvc.perform(post("/api/v1/saas/identity/sso/connections").with(stepUp(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alias\":\"x1\",\"preset\":\"OIDC\",\"displayName\":\"x\",\"clientId\":\"c\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-sso-connection"))
                .andExpect(jsonPath("$.violations.issuer").exists())
                .andExpect(jsonPath("$.violations.clientSecret").exists());
        // "SSO only" without a connection is refused
        mvc.perform(put("/api/v1/saas/identity/sso/policy").with(stepUp(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ssoOnlyRoleCodes\":[\"R_SSO_STAFF\"]}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("sso-connection-required"));

        String res = mvc.perform(post("/api/v1/saas/identity/sso/connections").with(stepUp(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(entra))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.syncStatus").value("SYNCED"))
                .andExpect(jsonPath("$.clientSecretSet").value(true))
                .andExpect(jsonPath("$.connection.clientSecret").doesNotExist())
                .andExpect(jsonPath("$.redirectUri").value(org.hamcrest.Matchers.endsWith("/endpoint")))
                .andReturn().getResponse().getContentAsString();
        UUID entraId = UUID.fromString(JsonPath.read(res, "$.id"));
        String broker = JsonPath.read(res, "$.brokerAlias");
        SsoConnection.BrokerDefinition b = idp.brokers(tenant).get(broker);
        assertThat(b.providerId()).isEqualTo("oidc");
        assertThat(b.firstBrokerLoginFlowAlias()).isNotBlank();
        assertThat(b.mappers()).extracting(SsoConnection.BrokerMapper::name).contains("yhrm-upn");
        assertThat(idp.brokerHasSecret(tenant, broker)).isTrue();
        // the secret never reaches the database
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.identity_provider_config c
                 where c.tenant_id = ? and row_to_json(c)::text like '%s3cr3t%'""", Integer.class, tenant)).isZero();
        mvc.perform(post("/api/v1/saas/identity/sso/connections").with(stepUp(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(entra))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("sso-alias-taken"));

        // a SAML IdP matched by employee code, JIT link off
        mvc.perform(post("/api/v1/saas/identity/sso/connections").with(stepUp(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"alias":"adfs","preset":"SAML","displayName":"ADFS","samlEntityId":"urn:adfs",
                                 "samlSsoUrl":"https://adfs.acme.vn/adfs/ls","samlSigningCert":"%s",
                                 "matchClaim":"EMPLOYEE_CODE","claimName":"employeeID","jitLink":false,"enabled":false}"""
                                .formatted(CERT)))
                .andExpect(status().isCreated());

        // D-dev3-09: no group goes "SSO only" before a successful test sign-in through a connection
        String policy = "{\"ssoOnlyRoleCodes\":[\"R_SSO_STAFF\"],\"version\":0}";
        mvc.perform(put("/api/v1/saas/identity/sso/policy").with(stepUp(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(policy))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("sso-test-login-required"));
        String testLogin = "/api/v1/saas/identity/sso/connections/" + entraId + "/test-login";
        mvc.perform(post(testLogin).with(stepUp(owner)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("sso-test-login-not-seen"));
        mvc.perform(post(testLogin).with(viaBroker(owner, broker)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.testLoginAt").isNotEmpty())
                .andExpect(jsonPath("$.testLoginUrl").value(org.hamcrest.Matchers.containsString("kc_idp_hint=" + broker)));
        // ... and never without a local Owner / Tenant Admin with MFA (the owner has not set MFA up yet)
        mvc.perform(put("/api/v1/saas/identity/sso/policy").with(stepUp(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(policy))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("sso-no-local-admin"));
        idp.user(owner.identityId()).mfaEnrolled = true;
        // the owner forced to SSO too leaves no local admin
        mvc.perform(put("/api/v1/saas/identity/sso/policy").with(stepUp(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ssoOnlyRoleCodes\":[\"R_SSO_STAFF\"],\"ownerPasswordKept\":false}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("sso-no-local-admin"));

        // "SSO only" for the staff role: the clerk, not the owner (password kept as break-glass)
        mvc.perform(put("/api/v1/saas/identity/sso/policy").with(stepUp(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(policy))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.testedConnections").value(1))
                .andExpect(jsonPath("$.localAdmins").value(1))
                .andExpect(jsonPath("$.ssoOnlyRoleCodes[0]").value("R_SSO_STAFF"))
                .andExpect(jsonPath("$.enabledConnections").value(1));
        assertThat(idp.user(clerk.identityId()).ssoOnly).isTrue();
        assertThat(idp.user(owner.identityId()).ssoOnly).isFalse();

        // the last local admin loses MFA: a warning, never a block
        idp.user(owner.identityId()).mfaEnrolled = false;
        assertThat(vn.yourhrm.shared.common.tenancy.TenantContext.callWith(
                new vn.yourhrm.shared.common.tenancy.TenantContext(tenant, null, null, null, null),
                () -> ssoService.warnWithoutLocalAdmin(tenant, null))).isTrue();
        idp.user(owner.identityId()).mfaEnrolled = true;

        // the last enabled connection cannot go while "SSO only" holds
        mvc.perform(delete("/api/v1/saas/identity/sso/connections/" + entraId).with(stepUp(owner)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("sso-only-needs-connection"));

        // Keycloak down: the change is kept as FAILED and pushed again later
        idp.failPolicyPush(tenant, true);
        mvc.perform(put("/api/v1/saas/identity/sso/connections/" + entraId).param("version", "1").with(stepUp(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(entra.replace("\"clientSecret\":\"s3cr3t\",", "")
                                .replace("Microsoft 365", "M365 (Acme)")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.syncStatus").value("FAILED"));
        idp.failPolicyPush(tenant, false);
        mvc.perform(post("/api/v1/saas/identity/sso/connections/" + entraId + "/push").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.syncStatus").value("SYNCED"));
        assertThat(idp.brokers(tenant).get(broker).displayName()).isEqualTo("M365 (Acme)");
        assertThat(idp.brokerHasSecret(tenant, broker)).isTrue();

        // clearing the groups releases everyone, then the connection can go
        mvc.perform(put("/api/v1/saas/identity/sso/policy").with(stepUp(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ssoOnlyRoleCodes\":[]}"))
                .andExpect(status().isOk());
        assertThat(idp.user(clerk.identityId()).ssoOnly).isFalse();
        mvc.perform(delete("/api/v1/saas/identity/sso/connections/" + entraId).with(stepUp(owner)))
                .andExpect(status().isNoContent());
        assertThat(idp.brokers(tenant)).doesNotContainKey(broker);
        mvc.perform(get("/api/v1/saas/identity/sso/connections").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));

        // every push is logged and the tables are row-audited
        assertThat(ADMIN.queryForList("""
                select distinct action from saas.identity_action where tenant_id = ? and action like 'SSO_%'""",
                String.class, tenant)).contains("SSO_CONNECTION_PUSHED", "SSO_CONNECTION_REMOVED", "SSO_ONLY_SET",
                "SSO_TEST_LOGIN", "SSO_NO_LOCAL_ADMIN");
        // D-dev3-10: each takeover-sensitive change is in the tenant audit and the owner is told
        assertThat(ADMIN.queryForList("""
                select change ->> 'settings' from audit.audit_event where tenant_id = ? and action = 'SSO_SETTING_CHANGED'
                 order by occurred_at""", String.class, tenant))
                .contains("IDENTITY_PROVIDER,CLAIM_MAPPING,JIT_LINK,EMAIL_DOMAINS", "SSO_ONLY", "IDENTITY_PROVIDER");
        relay.drain(500);
        worker.drain(50);
        assertThat(ADMIN.queryForList("""
                select distinct recipient_user_id from core.notification
                 where tenant_id = ? and event_code = 'core.SsoSettingChanged'""", UUID.class, tenant))
                .containsExactly(owner.userId());
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and object_type = 'identity_provider_config'""",
                Integer.class, tenant)).isPositive();
    }
    /** D-dev3-11: JIT link only to exactly one ACTIVE user of the same tenant; claim type only in the log. */
    @Test
    void jitLinksExistingUsersOnlyAndOnlyAdminsRemoveLinks() throws Exception {
        UUID tenant = FIX.tenant("sso-jit");
        TestUser owner = FIX.owner(tenant);
        UUID adminRole = FIX.role(tenant, "R_JIT_ADMIN", false, SaasPermissions.IDENTITY_POLICY_VIEW,
                SaasPermissions.IDENTITY_POLICY_UPDATE);
        FIX.assign(owner, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID other = FIX.tenant("sso-jit2");
        TestUser lan = FIX.user(tenant, "lan@jit.vn");
        TestUser twin1 = FIX.user(tenant, "twin@jit.vn");
        FIX.user(other, "minh@jit.vn"); // another tenant's user: never a candidate
        ADMIN.update("update core.user_account set email = login where tenant_id in (?, ?)", tenant, other);
        TestUser twin2 = FIX.user(tenant, "twin2@jit.vn");
        ADMIN.update("update core.user_account set email = 'twin@jit.vn' where tenant_id = ? and id = ?", tenant,
                twin2.userId());
        TestUser gone = FIX.user(tenant, "gone@jit.vn");
        ADMIN.update("update core.user_account set email = login, status = 'DEACTIVATED' where tenant_id = ? and id = ?",
                tenant, gone.userId());
        String res = mvc.perform(post("/api/v1/saas/identity/sso/connections").with(stepUp(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"alias":"gws","preset":"GOOGLE","displayName":"Google","clientId":"g-1",
                                 "clientSecret":"x","matchClaim":"EMAIL","emailDomains":["jit.vn"],"enabled":true}"""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(res, "$.id"));
        String broker = JsonPath.read(res, "$.brokerAlias");

        var ctx = new vn.yourhrm.shared.common.tenancy.TenantContext(tenant, null, null, null, null);
        java.util.function.Function<SsoJitLinkService.SignIn, SsoJitLinkService.Decision> decide = in -> {
            try {
                return vn.yourhrm.shared.common.tenancy.TenantContext.callWith(ctx, () -> jit.decide(in));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        SsoJitLinkService.Decision ok = decide.apply(new SsoJitLinkService.SignIn(broker, "LAN@jit.vn", true));
        assertThat(ok.linked()).isTrue();
        assertThat(ok.identityId()).isEqualTo(lan.identityId());
        assertThat(decide.apply(new SsoJitLinkService.SignIn(broker, "lan@jit.vn", false)).reason())
                .isEqualTo("EMAIL_NOT_VERIFIED");
        assertThat(decide.apply(new SsoJitLinkService.SignIn(broker, "twin@jit.vn", true)).reason())
                .isEqualTo("AMBIGUOUS");
        assertThat(decide.apply(new SsoJitLinkService.SignIn(broker, "gone@jit.vn", true)).reason())
                .isEqualTo("NO_MATCH");
        assertThat(decide.apply(new SsoJitLinkService.SignIn(broker, "minh@jit.vn", true)).reason())
                .isEqualTo("NO_MATCH");
        assertThat(decide.apply(new SsoJitLinkService.SignIn("t000000000000-nope", "lan@jit.vn", true)).reason())
                .isEqualTo("UNKNOWN_CONNECTION");
        // the log keeps the claim type and reason, never the e-mail
        assertThat(ADMIN.queryForList("""
                select action || ':' || coalesce(detail ->> 'reason', '-') || ':' || (detail ->> 'claimType')
                  from saas.identity_action where tenant_id = ? and action in ('SSO_LINKED', 'SSO_LINK_REJECTED')
                 order by occurred_at, id""", String.class, tenant)).containsExactly("SSO_LINKED:-:EMAIL",
                "SSO_LINK_REJECTED:EMAIL_NOT_VERIFIED:EMAIL", "SSO_LINK_REJECTED:AMBIGUOUS:EMAIL",
                "SSO_LINK_REJECTED:NO_MATCH:EMAIL", "SSO_LINK_REJECTED:NO_MATCH:EMAIL", "SSO_LINK_REJECTED:UNKNOWN_CONNECTION:-");
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.identity_action where tenant_id = ? and detail::text like '%jit.vn%'""",
                Integer.class, tenant)).isZero();

        // only a Tenant Admin removes a link (the user's own token has no permission), with step-up
        idp.linkBroker(lan.identityId(), broker);
        String unlink = "/api/v1/saas/identity/sso/connections/" + id + "/links/" + lan.userId();
        mvc.perform(delete(unlink).with(stepUp(lan))).andExpect(status().isForbidden());
        mvc.perform(delete(unlink).with(as(owner)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));
        mvc.perform(delete(unlink).with(stepUp(owner))).andExpect(status().isNoContent());
        assertThat(idp.brokerLinked(lan.identityId(), broker)).isFalse();
        assertThat(twin1.identityId()).isNotNull();
    }
}
