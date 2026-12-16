package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.saas.internal.infra.identity.InMemoryIdentityProvider;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * One person, accounts in several tenants (BR-SAAS-044): a one-time code made in tenant B, entered with a fresh MFA
 * sign-in from tenant A, re-points B's account to A's identity (B's former identity disabled, A's identity joins B's
 * Organization); both tenants show in the switcher; unlink restores B's own identity. Refusals: wrong/expired code,
 * the same account, a second link to the same tenant, a dedicated-realm tenant, no step-up.
 */
class IdentityLinkIT extends IntegrationTest {

    private static final String BASE = "/api/v1/saas/identity/me";

    @Autowired
    InMemoryIdentityProvider idp;

    private static RequestPostProcessor stepUp(UUID identity, UUID tenant) {
        return SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j.subject(identity.toString())
                .claim("tenant_id", tenant.toString()).claim("acr", "2")
                .claim("auth_time", Instant.now().getEpochSecond()));
    }

    private static RequestPostProcessor signedIn(UUID identity, UUID tenant) {
        return SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j.subject(identity.toString())
                .claim("tenant_id", tenant.toString()));
    }

    /** A token of a sign-in with the Keycloak organization scope (claim {@code organization}), no tenant_id. */
    private static RequestPostProcessor inOrganizations(UUID identity, java.util.Map<String, Object> orgs) {
        return SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j.subject(identity.toString())
                .claim("organization", orgs));
    }

    private static UUID other() {
        return UUID.randomUUID();
    }

    private String offer(TestUser user) throws Exception {
        String body = mvc.perform(post(BASE + "/links/code").with(as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").isString())
                .andExpect(jsonPath("$.expiresAt").isString())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.code");
    }

    private static String json(String code) {
        return "{\"code\":\"" + code + "\"}";
    }

    @Test
    void linkSwitchAndUnlink() throws Exception {
        UUID a = FIX.tenant("lnka");
        UUID b = FIX.tenant("lnkb");
        TestUser inA = FIX.user(a, "lan@a.local");
        TestUser inB = FIX.user(b, "lan@b.local");
        idp.member(a, inA.identityId());
        idp.member(b, inB.identityId());

        // without links the switcher holds only the current tenant
        mvc.perform(get(BASE + "/tenants").with(as(inA)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].tenantId").value(a.toString()))
                .andExpect(jsonPath("$[0].current").value(true));

        String code = offer(inB);
        assertThat(code).matches("[A-Z2-9]{5}-[A-Z2-9]{5}");
        assertThat(ADMIN.queryForObject("select count(*) from saas.identity_link where code_hash = ?", Integer.class,
                code)).isZero();

        // a fresh MFA sign-in is needed to enter it
        mvc.perform(post(BASE + "/links").with(as(inA)).contentType(MediaType.APPLICATION_JSON).content(json(code)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));
        // entering it in the account that made it
        mvc.perform(post(BASE + "/links").with(stepUp(inB.identityId(), b)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(code)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("link-same-account"));
        // a wrong code
        mvc.perform(post(BASE + "/links").with(stepUp(inA.identityId(), a)).contentType(MediaType.APPLICATION_JSON)
                        .content(json("AAAAA-BBBBB")))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-link-code"));

        // lower case, no dash: still accepted
        String typed = code.replace("-", "").toLowerCase();
        String linked = mvc.perform(post(BASE + "/links").with(stepUp(inA.identityId(), a))
                        .contentType(MediaType.APPLICATION_JSON).content(json(typed)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.homeTenantId").value(a.toString()))
                .andExpect(jsonPath("$.targetTenantId").value(b.toString()))
                .andReturn().getResponse().getContentAsString();
        String linkId = JsonPath.read(linked, "$.id");

        assertThat(ADMIN.queryForObject("select identity_id from core.user_account where tenant_id = ? and id = ?",
                UUID.class, b, inB.userId())).isEqualTo(inA.identityId());
        assertThat(idp.linkedMember(b, inA.identityId())).isTrue();
        assertThat(idp.user(inB.identityId()).enabled).isFalse();
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id in (?, ?) "
                + "and action = 'IDENTITY_LINKED'", Integer.class, a, b)).isEqualTo(2);
        // the code is single-use
        mvc.perform(post(BASE + "/links").with(stepUp(inA.identityId(), a)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(code)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-link-code"));

        // the same identity now signs in to B, and sees both tenants, the current one first
        mvc.perform(get(BASE + "/tenants").with(signedIn(inA.identityId(), b)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].tenantId").value(b.toString()))
                .andExpect(jsonPath("$[0].current").value(true))
                .andExpect(jsonPath("$[1].tenantId").value(a.toString()));
        mvc.perform(get(BASE + "/links").with(as(inA)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(linkId));

        // D-dev3-14: sign-in with the Organization chosen (scope organization:<alias>): the claim names the tenant
        mvc.perform(get(BASE + "/tenants").with(inOrganizations(inA.identityId(), java.util.Map.of(
                        "lnkb", java.util.Map.of("yhrm_tenant_id", java.util.List.of(b.toString()))))))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].tenantId").value(b.toString()))
                .andExpect(jsonPath("$[0].current").value(true));
        mvc.perform(get(BASE + "/tenants").with(inOrganizations(inA.identityId(), java.util.Map.of(
                        "lnka", java.util.Map.of("yhrm_tenant_id", java.util.List.of(a.toString())),
                        "lnkb", java.util.Map.of("yhrm_tenant_id", java.util.List.of(b.toString()))))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("organization-ambiguous"));
        mvc.perform(get(BASE + "/tenants").with(inOrganizations(inA.identityId(), java.util.Map.of())))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("organization-required"));
        // an Organization the identity has no account in: no user account there
        mvc.perform(get(BASE + "/tenants").with(inOrganizations(other(), java.util.Map.of(
                        "lnkb", java.util.Map.of("yhrm_tenant_id", java.util.List.of(b.toString()))))))
                .andExpect(status().isForbidden());

        // a second account of B cannot be linked to the same identity
        TestUser other = FIX.user(b, "lan2@b.local");
        idp.member(b, other.identityId());
        String code2 = offer(other);
        mvc.perform(post(BASE + "/links").with(stepUp(inA.identityId(), a)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(code2)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already-linked"));

        // unlink needs step-up, then restores B's own identity
        mvc.perform(delete(BASE + "/links/" + linkId).with(as(inA)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));
        mvc.perform(delete(BASE + "/links/" + linkId).with(stepUp(inA.identityId(), a)))
                .andExpect(status().isNoContent());
        assertThat(ADMIN.queryForObject("select identity_id from core.user_account where tenant_id = ? and id = ?",
                UUID.class, b, inB.userId())).isEqualTo(inB.identityId());
        assertThat(idp.user(inB.identityId()).enabled).isTrue();
        assertThat(idp.linkedMember(b, inA.identityId())).isFalse();
        mvc.perform(get(BASE + "/tenants").with(as(inA)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(delete(BASE + "/links/" + linkId).with(stepUp(inA.identityId(), a)))
                .andExpect(status().isNotFound());
    }

    @Test
    void expiredCodesProviderFailuresAndDedicatedTenantsAreRefused() throws Exception {
        UUID a = FIX.tenant("lnkc");
        UUID b = FIX.tenant("lnkd");
        TestUser inA = FIX.user(a, "minh@a.local");
        TestUser inB = FIX.user(b, "minh@b.local");
        idp.member(a, inA.identityId());
        idp.member(b, inB.identityId());

        String expired = offer(inB);
        ADMIN.update("update saas.identity_link set offered_at = now() - interval '20 minutes', "
                + "expires_at = now() - interval '5 minutes' where target_user_account_id = ? and status = 'OFFERED'",
                inB.userId());
        mvc.perform(post(BASE + "/links").with(stepUp(inA.identityId(), a)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(expired)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-link-code"));

        // the identity provider fails: nothing is changed
        String code = offer(inB);
        idp.failPolicyPush(b, true);
        try {
            mvc.perform(post(BASE + "/links").with(stepUp(inA.identityId(), a))
                            .contentType(MediaType.APPLICATION_JSON).content(json(code)))
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.code").value("identity-provider-unavailable"));
        } finally {
            idp.failPolicyPush(b, false);
        }
        assertThat(ADMIN.queryForObject("select identity_id from core.user_account where tenant_id = ? and id = ?",
                UUID.class, b, inB.userId())).isEqualTo(inB.identityId());
        assertThat(idp.user(inB.identityId()).enabled).isTrue();
        assertThat(ADMIN.queryForObject("select count(*) from saas.identity_link where target_user_account_id = ? "
                + "and status = 'LINKED'", Integer.class, inB.userId())).isZero();

        // a tenant with its own realm cannot be linked
        UUID d = FIX.tenant("lnke");
        String slug = ADMIN.queryForObject("select slug from saas.tenant where id = ?", String.class, d);
        ADMIN.update("update saas.tenant set tier = 'DEDICATED', identity_realm = ? where id = ?", "yhrm-t-" + slug, d);
        TestUser inD = FIX.user(d, "minh@d.local");
        mvc.perform(post(BASE + "/links/code").with(SecurityMockMvcRequestPostProcessors.jwt()
                        .jwt(j -> j.subject(inD.identityId().toString()).claim("tenant_id", d.toString())
                                .issuer("http://localhost:8180/realms/yhrm-t-" + slug))))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("link-dedicated-tenant"));
    }
}
