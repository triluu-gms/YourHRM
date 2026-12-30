package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_AUTHOR;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.saas.internal.application.identity.RealmTemplateSync;
import vn.yourhrm.saas.internal.application.tenant.IdentityProvisioning;
import vn.yourhrm.saas.internal.infra.identity.InMemoryRealmTemplateSync;
import vn.yourhrm.saas.internal.infra.identity.InMemoryIdentityProvisioning;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * EP-SAAS-01: assisted provisioning with automatic rollback (US-SAAS-004), owner activation (US-SAAS-005), state
 * transitions with history and their enforcement on tenant requests and on the job claim (US-SAAS-001/002), billing
 * parties (US-SAAS-003), tenant settings (US-SAAS-006) and module subscriptions (US-SAAS-007).
 */
class TenantLifecycleIT extends IntegrationTest {

    final UUID sales = Ids.newId();

    @Autowired
    IdentityProvisioning identity;

    InMemoryIdentityProvisioning fake() {
        return (InMemoryIdentityProvisioning) identity;
    }

    // ------------------------------------------------------------------------------------------------ provisioning

    @Test
    void provisioningCreatesAWorkingTenantAndTheOwnerActivatesIt() throws Exception {
        String sfx = Ids.newId().toString().substring(26);
        UUID pv = commercialFixtures(sfx);
        String slug = "acme-" + sfx;
        String body = provision(slug, pv, "LE" + sfx).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.steps.length()").value(8))
                .andExpect(jsonPath("$.steps[7].step").value("ACTIVATION"))
                .andExpect(jsonPath("$.durationMs").isNumber())
                .andReturn().getResponse().getContentAsString();
        UUID tenant = UUID.fromString(JsonPath.read(body, "$.tenantId"));
        UUID runId = UUID.fromString(JsonPath.read(body, "$.id"));
        mvc.perform(get("/api/v1/platform/tenants/provisioning-runs/" + runId).with(op()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));

        Map<String, Object> t = ADMIN.queryForMap("select state, owner_identity_id from saas.tenant where id = ?", tenant);
        assertThat(t.get("state")).isEqualTo("ACTIVE");
        UUID ownerIdentity = (UUID) t.get("owner_identity_id");
        assertThat(ownerIdentity).isNotNull();
        assertThat(count("select count(*) from saas.tenant_placement where tenant_id = ? and state = 'ACTIVE'", tenant))
                .isEqualTo(1);
        UUID le = ADMIN.queryForObject("select id from core.legal_entity where tenant_id = ?", UUID.class, tenant);
        assertThat(count("select count(*) from saas.billing_party_legal_entity where tenant_id = ? and legal_entity_id = ?",
                tenant, le)).isEqualTo(1);
        assertThat(count("select count(*) from core.company_group where tenant_id = ?", tenant)).isEqualTo(1);
        // CORE-P2-03: a new tenant starts with reorg packages (simple renames stay direct)
        assertThat(ADMIN.queryForObject("""
                select value #>> '{}' from core.setting_value
                 where tenant_id = ? and setting_key = 'core.org_change_mode' and scope_level = 'TENANT'""",
                String.class, tenant)).isEqualTo("PACKAGE_EXCEPT_RENAME");
        UUID ownerUser = ADMIN.queryForObject("select id from core.user_account where tenant_id = ? and identity_id = ?",
                UUID.class, tenant, ownerIdentity);
        assertThat(count("""
                select count(*) from core.role_assignment a join core.role r on r.tenant_id = a.tenant_id and r.id = a.role_id
                 where a.tenant_id = ? and a.user_id = ? and r.code = 'TENANT_OWNER'""", tenant, ownerUser)).isEqualTo(1);
        assertThat(count("select count(*) from saas.entitlement where tenant_id = ? and source = 'BASELINE'", tenant))
                .isEqualTo(count("select count(distinct feature_key) from saas.baseline_capability where valid_to is null"));
        assertThat(ADMIN.queryForList("select item_code from saas.subscription_item where tenant_id = ? order by 1",
                String.class, tenant)).containsExactly("core", "hr", "pay");
        assertThat(ADMIN.queryForList("select event_type from saas.outbox_event where tenant_id = ? order by id",
                String.class, tenant)).contains("saas.TenantProvisioned", "saas.TenantStateChanged");
        assertThat(ADMIN.queryForList("select to_state from saas.tenant_state_transition where tenant_id = ? order by id",
                String.class, tenant)).containsExactly("PROVISIONING", "ACTIVE");
        assertThat(fake().sent()).anySatisfy(s -> assertThat(s.identityId()).isEqualTo(ownerIdentity));
        assertThat(count("select count(*) from saas.owner_activation where tenant_id = ? and status = 'PENDING'", tenant))
                .isEqualTo(1);

        // the slug is taken now
        provision(slug, pv, "LE" + sfx).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("slug-taken"));

        // US-SAAS-005: only the invited owner, only after password + MFA setup, only once
        TestUser owner = new TestUser(tenant, ownerUser, ownerIdentity, "owner");
        mvc.perform(post("/api/v1/saas/tenant/owner-activation/confirm").with(as(owner)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("activation-incomplete"));
        fake().completeSetup(ownerIdentity);
        mvc.perform(post("/api/v1/saas/tenant/owner-activation/confirm").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVATED"));
        mvc.perform(post("/api/v1/saas/tenant/owner-activation/confirm").with(as(owner)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("no-pending-activation"));
        mvc.perform(post("/api/v1/platform/tenants/" + tenant + "/owner-activations").with(op()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already-activated"));
        assertThat(count("select count(*) from saas.platform_audit_event where tenant_id = ? and action = 'OWNER_ACTIVATED'",
                tenant)).isEqualTo(1);
    }

    /** A bearer token of {@code user} issued by the Keycloak realm {@code realm} (SP-8 decision c). */
    static RequestPostProcessor fromRealm(TestUser user, String realm) {
        return jwt().jwt(j -> j.subject(user.identityId().toString()).claim("tenant_id", user.tenantId().toString())
                .issuer("http://localhost:8180/realms/" + realm));
    }

    @Test
    void aDedicatedTenantSignsInThroughItsOwnRealmOnly() throws Exception {
        String sfx = Ids.newId().toString().substring(26);
        UUID pv = commercialFixtures(sfx);
        String slug = "ded-" + sfx;
        String realm = "yhrm-t-" + slug;
        String body = provision(slug, pv, "LE" + sfx, "DEDICATED").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.steps[0].ref.tier").value("DEDICATED"))
                .andExpect(jsonPath("$.steps[1].ref.realm").value(realm))
                .andReturn().getResponse().getContentAsString();
        UUID tenant = UUID.fromString(JsonPath.read(body, "$.tenantId"));
        Map<String, Object> t = ADMIN.queryForMap(
                "select tier, identity_realm, owner_identity_id from saas.tenant where id = ?", tenant);
        assertThat(t.get("tier")).isEqualTo("DEDICATED");
        assertThat(t.get("identity_realm")).isEqualTo(realm);
        assertThat(fake().realmExists(realm)).isTrue();
        assertThat(count("select count(*) from saas.tenant_placement where tenant_id = ? and tier = 'DEDICATED'", tenant))
                .isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select payload->>'tier' from saas.outbox_event where tenant_id = ? and event_type = 'saas.TenantProvisioned'""",
                String.class, tenant)).isEqualTo("DEDICATED");

        UUID ownerIdentity = (UUID) t.get("owner_identity_id");
        UUID ownerUser = ADMIN.queryForObject("select id from core.user_account where tenant_id = ? and identity_id = ?",
                UUID.class, tenant, ownerIdentity);
        TestUser owner = new TestUser(tenant, ownerUser, ownerIdentity, "owner");
        // a token of the shared realm, or of another tenant's realm, never acts for the dedicated tenant
        mvc.perform(post("/api/v1/saas/tenant/owner-activation/confirm").with(fromRealm(owner, "yourhrm")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("wrong-realm"));
        mvc.perform(post("/api/v1/saas/tenant/owner-activation/confirm").with(fromRealm(owner, "yhrm-t-other")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("wrong-realm"));
        mvc.perform(post("/api/v1/saas/tenant/owner-activation/confirm").with(as(owner)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("wrong-realm"));
        // its own realm's token does; the set-up is checked in that realm
        mvc.perform(post("/api/v1/saas/tenant/owner-activation/confirm").with(fromRealm(owner, realm)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("activation-incomplete"));
        fake().completeSetup(ownerIdentity);
        mvc.perform(post("/api/v1/saas/tenant/owner-activation/confirm").with(fromRealm(owner, realm)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVATED"));

        // and a dedicated realm's token never acts for a SHARED tenant
        TestUser shared = FIX.user(FIX.tenant("shr" + sfx), "u1");
        mvc.perform(post("/api/v1/saas/tenant/owner-activation/confirm").with(fromRealm(shared, realm)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("wrong-realm"));
        mvc.perform(post("/api/v1/saas/tenant/owner-activation/confirm").with(fromRealm(shared, "yourhrm")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("no-pending-activation"));

        mvc.perform(post("/api/v1/platform/tenants").with(op()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"slug\":\"abc\",\"name\":\"x\",\"tier\":\"PRIVATE\"}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-tenant"));
    }

    @Autowired
    RealmTemplateSync realmSync;

    InMemoryRealmTemplateSync fakeSync() {
        return (InMemoryRealmTemplateSync) realmSync;
    }

    ResultActions syncRealms(String body) throws Exception {
        return mvc.perform(post("/api/v1/platform/ops/identity-realms/sync").with(asOperator(sales, PLATFORM_OPS))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void theDedicatedRealmsAreSyncedWithTheSharedRealm() throws Exception {
        String sfx = Ids.newId().toString().substring(26);
        UUID pv = commercialFixtures(sfx);
        String slug = "dsync-" + sfx;
        String realm = "yhrm-t-" + slug;
        String body = provision(slug, pv, "LE" + sfx, "DEDICATED").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID tenant = UUID.fromString(JsonPath.read(body, "$.tenantId"));
        String mine = "$.realms[?(@.realm == '" + realm + "')]";
        fakeSync().setTemplate("template-a");

        mvc.perform(get("/api/v1/platform/ops/identity-realms").with(asOperator(sales, PLATFORM_OPS)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.templateFingerprint").value("template-a"))
                .andExpect(jsonPath(mine + ".status").value("OUTDATED"))
                .andExpect(jsonPath(mine + ".tenantId").value(tenant.toString()));
        syncRealms("{\"tenantId\":\"" + tenant + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.realms.length()").value(1))
                .andExpect(jsonPath("$.realms[0].status").value("SYNCED"))
                .andExpect(jsonPath("$.realms[0].appliedFingerprint").value("template-a"));
        syncRealms("{\"tenantId\":\"" + tenant + "\"}").andExpect(jsonPath("$.realms[0].status").value("UP_TO_DATE"));
        syncRealms("{\"tenantId\":\"" + tenant + "\",\"force\":true}")
                .andExpect(jsonPath("$.realms[0].status").value("SYNCED"));

        // the shared realm changed: every dedicated realm is synced by the next run, a failing one is reported
        fakeSync().setTemplate("template-b");
        fakeSync().failNext(realm);
        syncRealms("").andExpect(status().isOk()).andExpect(jsonPath(mine + ".status").value("FAILED"))
                .andExpect(jsonPath(mine + ".appliedFingerprint").value("template-a"));
        syncRealms("{}").andExpect(jsonPath(mine + ".status").value("SYNCED"))
                .andExpect(jsonPath(mine + ".appliedFingerprint").value("template-b"));
        assertThat(ADMIN.queryForList("""
                select action from saas.platform_audit_event
                 where tenant_id = ? and action like 'IDENTITY_REALM_SYNC%' order by occurred_at, id""", String.class, tenant))
                .containsExactly("IDENTITY_REALM_SYNCED", "IDENTITY_REALM_SYNCED", "IDENTITY_REALM_SYNC_FAILED",
                        "IDENTITY_REALM_SYNCED");

        fakeSync().remove(realm);
        syncRealms("{\"tenantId\":\"" + tenant + "\"}").andExpect(jsonPath("$.realms[0].status").value("MISSING"));
        // a SHARED tenant has no realm of its own; only PLATFORM_OPS may sync
        syncRealms("{\"tenantId\":\"" + Ids.newId() + "\"}").andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/platform/ops/identity-realms/sync").with(op())
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
    }

    @Test
    void aFailedDedicatedProvisioningDeletesItsRealmAndFreesTheName() throws Exception {
        String sfx = Ids.newId().toString().substring(26);
        UUID pv = commercialFixtures(sfx);
        String slug = "dfail-" + sfx;
        String realm = "yhrm-t-" + slug;
        fake().failNext("inviteOwner");
        String body = provision(slug, pv, "LE" + sfx, "DEDICATED").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ROLLED_BACK"))
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.startsWith("IDENTITY")))
                .andReturn().getResponse().getContentAsString();
        UUID tenant = UUID.fromString(JsonPath.read(body, "$.tenantId"));
        assertThat(fake().realmExists(realm)).isFalse();
        assertThat(ADMIN.queryForObject("select identity_realm from saas.tenant where id = ?", String.class, tenant))
                .isNull();
        provision(slug, pv, "LE" + sfx, "DEDICATED").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));
        assertThat(fake().realmExists(realm)).isTrue();
    }

    @Test
    void aTerminatingDedicatedTenantsRealmIsClosedForSignIn() throws Exception {
        String sfx = Ids.newId().toString().substring(26);
        UUID pv = commercialFixtures(sfx);
        String slug = "dterm-" + sfx;
        String realm = "yhrm-t-" + slug;
        String body = provision(slug, pv, "LE" + sfx, "DEDICATED").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID tenant = UUID.fromString(JsonPath.read(body, "$.tenantId"));
        assertThat(fake().realmEnabled(realm)).contains(true);

        // a suspension keeps sign-in open (the owner may still sign in to a locked tenant)
        state(tenant, "SUSPENDED_LOCKED", "Unpaid").andExpect(status().isOk());
        assertThat(fake().realmEnabled(realm)).contains(true);

        // the identity provider fails: the transition is refused and nothing changes
        fake().failNext("setRealmEnabled");
        state(tenant, "TERMINATING", "Contract ended").andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("identity-provider-unavailable"));
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, tenant))
                .isEqualTo("SUSPENDED");
        assertThat(fake().realmEnabled(realm)).contains(true);

        state(tenant, "TERMINATING", "Contract ended").andExpect(status().isOk());
        assertThat(fake().realmEnabled(realm)).contains(false);
        mvc.perform(get("/api/v1/platform/ops/identity-realms").with(asOperator(sales, PLATFORM_OPS)))
                .andExpect(jsonPath("$.realms[?(@.realm == '" + realm + "')].enabled").value(false));

        // the realm was opened behind the platform's back (or a commit failed): the sync closes it again
        fake().setRealmEnabled(realm, true);
        syncRealms("{\"tenantId\":\"" + tenant + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.realms[0].enabled").value(false));
        assertThat(fake().realmEnabled(realm)).contains(false);

        // back to ACTIVE opens it
        state(tenant, "ACTIVE", "Renewed").andExpect(status().isOk());
        assertThat(fake().realmEnabled(realm)).contains(true);
        assertThat(ADMIN.queryForList("""
                select action || coalesce(':' || (detail ->> 'reconciled'), '') from saas.platform_audit_event
                 where tenant_id = ? and action in ('IDENTITY_REALM_ENABLED', 'IDENTITY_REALM_DISABLED')
                 order by occurred_at, id""", String.class, tenant))
                .containsExactly("IDENTITY_REALM_DISABLED", "IDENTITY_REALM_DISABLED:true", "IDENTITY_REALM_ENABLED");
    }

    @Test
    void aTerminatingSharedTenantsOwnAccountsAreClosedForSignIn() throws Exception {
        String sfx = Ids.newId().toString().substring(26);
        UUID pv = commercialFixtures(sfx);
        String body = provision("sterm-" + sfx, pv, "LE" + sfx, "SHARED").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID tenant = UUID.fromString(JsonPath.read(body, "$.tenantId"));
        UUID owner = ADMIN.queryForObject("select owner_identity_id from saas.tenant where id = ?", UUID.class, tenant);
        String org = fake().organizationOf(tenant).orElseThrow();
        // a user who also works for another tenant keeps signing in
        String other = provision("stoth-" + sfx, pv, "LO" + sfx, "SHARED").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID otherOwner = ADMIN.queryForObject("select owner_identity_id from saas.tenant where id = ?", UUID.class,
                UUID.fromString(JsonPath.read(other, "$.tenantId")));
        fake().addMember(org, otherOwner);

        fake().failNext("setOrganizationSignIn");
        state(tenant, "TERMINATING", "Contract ended").andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("identity-provider-unavailable"));
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, tenant))
                .isEqualTo("ACTIVE");
        assertThat(fake().userEnabled(owner)).isTrue();

        state(tenant, "TERMINATING", "Contract ended").andExpect(status().isOk());
        assertThat(fake().userEnabled(owner)).isFalse();
        assertThat(fake().userEnabled(otherOwner)).isTrue();
        state(tenant, "ACTIVE", "Renewed").andExpect(status().isOk());
        assertThat(fake().userEnabled(owner)).isTrue();
        assertThat(ADMIN.queryForList("""
                select action || ':' || (detail ->> 'accountsChanged') || '/' || (detail ->> 'accountsLeftOpen')
                  from saas.platform_audit_event
                 where tenant_id = ? and action like 'IDENTITY_SIGN_IN_%' order by occurred_at, id""",
                String.class, tenant))
                .containsExactly("IDENTITY_SIGN_IN_CLOSED:1/1", "IDENTITY_SIGN_IN_OPENED:1/0");
    }

    ResultActions purgeIdentity(UUID tenant, String body) throws Exception {
        return mvc.perform(post("/api/v1/platform/tenants/" + tenant + "/purge/identity")
                .with(asOperator(sales, PLATFORM_OPS)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void thePurgeDeletesATerminatedDedicatedTenantsOwnRealm() throws Exception {
        String sfx = Ids.newId().toString().substring(26);
        UUID pv = commercialFixtures(sfx);
        String slug = "dpurge-" + sfx;
        String realm = "yhrm-t-" + slug;
        String body = provision(slug, pv, "LE" + sfx, "DEDICATED").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID tenant = UUID.fromString(JsonPath.read(body, "$.tenantId"));
        String why = "{\"reason\":\"OPS-77 purge\"}";

        // not while the tenant may still come back, never without a reason, only PLATFORM_OPS
        purgeIdentity(tenant, why).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("tenant-not-terminated"));
        state(tenant, "TERMINATING", "Contract ended").andExpect(status().isOk());
        assertThat(fake().realmEnabled(realm)).contains(false);
        purgeIdentity(tenant, why).andExpect(status().isConflict());
        state(tenant, "TERMINATED", "Retention over").andExpect(status().isOk());
        purgeIdentity(tenant, "{}").andExpect(status().isUnprocessableContent());
        mvc.perform(post("/api/v1/platform/tenants/" + tenant + "/purge/identity").with(op())
                .contentType(MediaType.APPLICATION_JSON).content(why)).andExpect(status().isForbidden());
        assertThat(fake().realmExists(realm)).isTrue();

        // a failure leaves everything as it was and is audited; the next run deletes the realm
        fake().failNext("deleteRealm");
        purgeIdentity(tenant, why).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
        assertThat(fake().realmExists(realm)).isTrue();
        purgeIdentity(tenant, why).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DELETED"))
                .andExpect(jsonPath("$.realm").value(realm)).andExpect(jsonPath("$.purgedAt").isNotEmpty());
        assertThat(fake().realmExists(realm)).isFalse();
        purgeIdentity(tenant, why).andExpect(jsonPath("$.status").value("ALREADY_DELETED"));
        assertThat(ADMIN.queryForObject("select identity_realm from saas.tenant where id = ?", String.class, tenant))
                .isEqualTo(realm);
        assertThat(ADMIN.queryForList("""
                select action from saas.platform_audit_event
                 where tenant_id = ? and action in ('IDENTITY_PURGE_FAILED', 'IDENTITY_REALM_DELETED')
                 order by occurred_at, id""",
                String.class, tenant)).containsExactly("IDENTITY_PURGE_FAILED", "IDENTITY_REALM_DELETED");
        assertThat(ADMIN.queryForObject("""
                select detail ->> 'reason' from saas.platform_audit_event
                 where tenant_id = ? and action = 'IDENTITY_REALM_DELETED'""", String.class, tenant))
                .isEqualTo("OPS-77 purge");
        // the realm sync leaves a terminated tenant alone
        syncRealms("{\"tenantId\":\"" + tenant + "\"}").andExpect(status().isNotFound());

        purgeIdentity(Ids.newId(), why).andExpect(status().isNotFound());
    }

    @Test
    void thePurgeDeletesATerminatedSharedTenantsOrganizationAndItsOwnUsers() throws Exception {
        String sfx = Ids.newId().toString().substring(26);
        UUID pv = commercialFixtures(sfx);
        String body = provision("spurge-" + sfx, pv, "LE" + sfx, "SHARED").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID tenant = UUID.fromString(JsonPath.read(body, "$.tenantId"));
        UUID owner = ADMIN.queryForObject("select owner_identity_id from saas.tenant where id = ?", UUID.class, tenant);
        String org = fake().organizationOf(tenant).orElseThrow();
        // a user who also works for another tenant keeps the account and only loses this membership
        String other = provision("sother-" + sfx, pv, "LO" + sfx, "SHARED").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID otherTenant = UUID.fromString(JsonPath.read(other, "$.tenantId"));
        UUID otherOwner = ADMIN.queryForObject("select owner_identity_id from saas.tenant where id = ?", UUID.class,
                otherTenant);
        fake().addMember(org, otherOwner);
        String why = "{\"reason\":\"OPS-78 purge\"}";

        purgeIdentity(tenant, why).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("tenant-not-terminated"));
        state(tenant, "TERMINATING", "Contract ended").andExpect(status().isOk());
        assertThat(fake().userEnabled(owner)).isFalse();
        state(tenant, "TERMINATED", "Retention over").andExpect(status().isOk());

        fake().failNext("purgeOrganization");
        purgeIdentity(tenant, why).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
        assertThat(fake().organizationExists(org)).isTrue();
        purgeIdentity(tenant, why).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DELETED"))
                .andExpect(jsonPath("$.tier").value("SHARED")).andExpect(jsonPath("$.organizationId").value(org))
                .andExpect(jsonPath("$.usersDeleted").value(1)).andExpect(jsonPath("$.usersKept").value(1));
        assertThat(fake().organizationExists(org)).isFalse();
        assertThat(fake().userExists(owner)).isFalse();
        assertThat(fake().userExists(otherOwner)).isTrue();
        assertThat(fake().organizationOf(otherTenant)).isPresent();
        purgeIdentity(tenant, why).andExpect(jsonPath("$.status").value("ALREADY_DELETED"));
        assertThat(ADMIN.queryForObject("""
                select (detail ->> 'usersDeleted') || '/' || (detail ->> 'usersKept') from saas.platform_audit_event
                 where tenant_id = ? and action = 'IDENTITY_ORGANIZATION_DELETED'""", String.class, tenant))
                .isEqualTo("1/1");

        // a tenant whose Organization is already gone is marked done
        String gone = provision("sgone-" + sfx, pv, "LG" + sfx, "SHARED").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID goneTenant = UUID.fromString(JsonPath.read(gone, "$.tenantId"));
        fake().deleteOrganization(null, fake().organizationOf(goneTenant).orElseThrow());
        state(goneTenant, "TERMINATING", "Contract ended").andExpect(status().isOk());
        state(goneTenant, "TERMINATED", "Retention over").andExpect(status().isOk());
        purgeIdentity(goneTenant, why).andExpect(jsonPath("$.status").value("NO_ORGANIZATION"))
                .andExpect(jsonPath("$.purgedAt").isNotEmpty());
    }

    @Test
    void aFailingStepRollsTheWholeProvisioningBack() throws Exception {
        String sfx = Ids.newId().toString().substring(26);
        UUID pv = commercialFixtures(sfx);
        String slug = "fail-" + sfx;
        fake().failNext("sendActivation");
        String body = provision(slug, pv, "LE" + sfx).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ROLLED_BACK"))
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.startsWith("ACTIVATION")))
                .andReturn().getResponse().getContentAsString();
        UUID tenant = UUID.fromString(JsonPath.read(body, "$.tenantId"));
        Map<String, Object> t = ADMIN.queryForMap("select state, slug, owner_identity_id from saas.tenant where id = ?",
                tenant);
        assertThat(t.get("state")).isEqualTo("TERMINATED");
        assertThat(t.get("slug")).isNotEqualTo(slug);
        assertThat(fake().userExists((UUID) t.get("owner_identity_id"))).isFalse();
        assertThat(count("select count(*) from core.legal_entity where tenant_id = ?", tenant)).isZero();
        assertThat(count("select count(*) from core.user_account where tenant_id = ?", tenant)).isZero();
        assertThat(count("select count(*) from saas.tenant_placement where tenant_id = ? and state = 'RETIRED'", tenant))
                .isEqualTo(1);
        assertThat(count("select count(*) from saas.subscription where tenant_id = ? and status <> 'CANCELLED'", tenant))
                .isZero();
        assertThat(count("""
                select count(*) from saas.platform_audit_event
                 where tenant_id = ? and action = 'TENANT_PROVISIONING_FAILED'""", tenant)).isEqualTo(1);
        // the slug is free again
        provision(slug, pv, "LE" + sfx).andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("SUCCEEDED"));

        // a wizard error creates nothing
        mvc.perform(post("/api/v1/platform/tenants").with(op()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"slug\":\"X\"}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-slug"));
        mvc.perform(post("/api/v1/platform/tenants").with(asOperator(sales, LEGAL_AUTHOR))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------------------------------------ state

    @Test
    void suspensionIsEnforcedOnRequestsWithTheAllowList() throws Exception {
        UUID tenant = FIX.tenant("susp");
        TestUser owner = FIX.owner(tenant);
        ADMIN.update("update saas.tenant set owner_identity_id = ? where id = ?", owner.identityId(), tenant);
        TestUser admin = FIX.user(tenant, "admin-" + tenant.toString().substring(24));
        UUID role = FIX.role(tenant, "SETTINGS_ADMIN", false, "saas.tenant_settings.update");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser employee = FIX.user(tenant, "emp-" + tenant.toString().substring(24));

        // US-SAAS-006: defaults, then an audited change
        mvc.perform(get("/api/v1/saas/tenant/settings").with(as(employee))).andExpect(status().isOk())
                .andExpect(jsonPath("$.timeZone").value("Asia/Ho_Chi_Minh"))
                .andExpect(jsonPath("$.currencyCode").value("VND"));
        settings(admin, 0, "{\"defaultLocale\":\"en-US\",\"weekStartDay\":7,\"dateFormat\":\"yyyy-MM-dd\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.defaultLocale").value("en-US"))
                .andExpect(jsonPath("$.version").value(1));
        settings(admin, 0, "{\"weekStartDay\":1}").andExpect(status().isConflict());
        settings(admin, 1, "{\"timeZone\":\"Mars/Base\"}").andExpect(status().isUnprocessableContent());
        settings(employee, 1, "{\"weekStartDay\":1}").andExpect(status().isForbidden());
        assertThat(count("""
                select count(*) from audit.audit_event where tenant_id = ? and object_type = 'tenant_settings'""",
                tenant)).isGreaterThanOrEqualTo(1);

        // US-SAAS-001: transitions with reason and history
        state(tenant, "SUSPENDED_READ_ONLY", null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason-required"));
        state(tenant, "ACTIVE", "no-op").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("invalid-transition"));
        state(tenant, "PURGED", "x").andExpect(status().isUnprocessableContent());
        state(tenant, "SUSPENDED_READ_ONLY", "Invoice 2026-11 unpaid D+30").andExpect(status().isOk())
                .andExpect(jsonPath("$.tenant.state").value("SUSPENDED"))
                .andExpect(jsonPath("$.tenant.suspensionMode").value("READ_ONLY"))
                .andExpect(jsonPath("$.transitions[0].reason").value("Invoice 2026-11 unpaid D+30"))
                .andExpect(jsonPath("$.transitions[0].actorId").value(sales.toString()));

        // US-SAAS-002 read-only: reads work, writes do not
        mvc.perform(get("/api/v1/saas/tenant/settings").with(as(employee))).andExpect(status().isOk());
        settings(admin, 1, "{\"weekStartDay\":1}").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("tenant-read-only"));
        // the own payslip is allow-listed: whatever the answer, it is not the suspension refusal
        mvc.perform(get("/api/v1/payroll/payslips/ess").with(as(employee)))
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).doesNotContain("tenant-read-only"));

        // locked: only the owner gets in (read-only); the allow-list stays open for everyone
        state(tenant, "SUSPENDED_LOCKED", "D+60").andExpect(status().isOk());
        mvc.perform(get("/api/v1/saas/tenant/settings").with(as(employee))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("tenant-locked"));
        mvc.perform(get("/api/v1/saas/tenant/settings").with(as(owner))).andExpect(status().isOk());
        settings(owner, 1, "{\"weekStartDay\":1}").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("tenant-read-only"));
        mvc.perform(get("/api/v1/payroll/pit/ess/certificates").with(as(employee)))
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).doesNotContain("tenant-locked"));

        // jobs of the suspended tenant wait, except allow-listed event deliveries (ADR-0011 §6)
        String queue = "it-q-" + tenant.toString().substring(24);
        UUID paused = job(tenant, queue, "pay.SomethingHappened");
        UUID allowed = job(tenant, queue, "saas.TenantStateChanged");
        assertThat(claim(queue)).containsExactly(allowed);
        assertThat(claim(queue)).isEmpty();

        // reactivation
        state(tenant, "ACTIVE", "Paid").andExpect(status().isOk()).andExpect(jsonPath("$.transitions.length()").value(3));
        settings(admin, 1, "{\"weekStartDay\":1}").andExpect(status().isOk());
        mvc.perform(get("/api/v1/saas/tenant/settings").with(as(employee))).andExpect(status().isOk());
        assertThat(claim(queue)).containsExactly(paused);
        assertThat(count("""
                select count(*) from saas.outbox_event where tenant_id = ? and event_type = 'saas.TenantStateChanged'""",
                tenant)).isEqualTo(3);
    }

    // ------------------------------------------------------------------------------------------------ commercial

    @Test
    void billingPartiesAndModuleSubscriptions() throws Exception {
        String sfx = Ids.newId().toString().substring(26);
        UUID pv = commercialFixtures(sfx);
        UUID tenant = FIX.tenant("com");
        TestUser owner = FIX.owner(tenant);
        UUID le1 = FIX.legalEntity(tenant, "A" + sfx);
        UUID le2 = FIX.legalEntity(tenant, "B" + sfx);

        // US-SAAS-003
        String base = "/api/v1/platform/tenants/" + tenant + "/billing-parties";
        mvc.perform(post(base).with(op()).contentType(MediaType.APPLICATION_JSON).content("""
                        {"buyerTaxCode":"12AB","buyerName":"X","buyerAddress":"Y"}"""))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-tax-code"));
        String parties = mvc.perform(post(base).with(op()).contentType(MediaType.APPLICATION_JSON).content("""
                        {"buyerTaxCode":"0312345678","buyerName":"Công ty A","buyerAddress":"HCM",
                         "einvoiceEmail":"ap@a.vn","legalEntityIds":["%s","%s"]}""".formatted(le1, le2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].legalEntityIds.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        UUID party = UUID.fromString(JsonPath.read(parties, "$[0].id"));
        mvc.perform(post(base).with(op()).contentType(MediaType.APPLICATION_JSON).content("""
                        {"buyerTaxCode":"0312345678-001","buyerName":"Chi nhánh B","buyerAddress":"HN",
                         "legalEntityIds":["%s"]}""".formatted(le2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].legalEntityIds.length()").value(1))
                .andExpect(jsonPath("$[1].legalEntityIds[0]").value(le2.toString()));
        mvc.perform(put(base + "/" + party).param("version", "0").with(op()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"buyerTaxCode\":\"0312345678\",\"buyerName\":\"Công ty A mới\",\"buyerAddress\":\"HCM\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].buyerName").value("Công ty A mới"));
        mvc.perform(put(base + "/" + party).param("version", "0").with(op()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"buyerTaxCode\":\"0312345678\",\"buyerName\":\"Z\",\"buyerAddress\":\"HCM\"}"))
                .andExpect(status().isConflict());

        // US-SAAS-007
        String com = "/api/v1/platform/commercial/tenants/" + tenant;
        mvc.perform(post(com + "/subscriptions").with(op()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planVersionId\":\"%s\",\"startDate\":\"2026-01-01\"}".formatted(pv)))
                .andExpect(status().isOk());
        module(com, "{\"code\":\"rec\",\"startDate\":\"2026-01-01\"}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("module-dependency"));
        module(com, "{\"code\":\"bogus\",\"startDate\":\"2026-01-01\"}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown-module"));
        module(com, "{\"code\":\"hr\",\"startDate\":\"2026-01-01\",\"priceOverride\":25000,\"committedSeats\":40}")
                .andExpect(status().isOk());
        String view = module(com, "{\"code\":\"rec\",\"startDate\":\"2026-02-01\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.modules.length()").value(3))
                .andReturn().getResponse().getContentAsString();
        module(com, "{\"code\":\"hr\",\"startDate\":\"2026-03-01\"}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("module-overlap"));
        String hr = JsonPath.<List<String>>read(view, "$.modules[?(@.itemCode == 'hr')].id").getFirst();
        String rec = JsonPath.<List<String>>read(view, "$.modules[?(@.itemCode == 'rec')].id").getFirst();
        String core = JsonPath.<List<String>>read(view, "$.modules[?(@.itemCode == 'core')].id").getFirst();
        end(com, hr, "2026-05-31").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("module-dependency"));
        end(com, core, "2026-05-31").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("core-mandatory"));
        end(com, rec, "2026-05-31").andExpect(status().isOk());
        end(com, hr, "2026-06-30").andExpect(status().isOk());

        // the module items decide the modules; an ended module is no longer entitled, nothing is deleted
        mvc.perform(get("/api/v1/saas/me/capabilities").with(as(owner)).param("asOf", "2026-03-01"))
                .andExpect(jsonPath("$.modules").value(org.hamcrest.Matchers.containsInAnyOrder("core", "hr", "rec")));
        mvc.perform(get("/api/v1/saas/me/capabilities").with(as(owner)).param("asOf", "2026-07-01"))
                .andExpect(jsonPath("$.modules").value(org.hamcrest.Matchers.contains("core")));
        assertThat(count("select count(*) from saas.subscription_item where tenant_id = ?", tenant)).isEqualTo(3);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    org.springframework.test.web.servlet.request.RequestPostProcessor op() {
        return asOperator(sales, COMMERCIAL_ADMIN);
    }

    UUID commercialFixtures(String sfx) {
        if (count("select count(*) from saas.legal_param_pack where status = 'PUBLISHED'") == 0) {
            ADMIN.update("""
                    insert into saas.legal_param_pack (pack_code, pack_version, title, status, published_at, content_sha256)
                    values ('IT-TENANT', 1, 'IT tenant pack', 'PUBLISHED', now(), 'it')
                    on conflict do nothing""");
        }
        ADMIN.update("""
                insert into saas.baseline_capability (feature_key, owner_module, description, valid_from)
                values ('baseline.it_tenant', 'saas', 'IT', date '2020-01-01'),
                       ('baseline.people.master', 'hr', 'People master data', date '2020-01-01'),
                       ('baseline.att.excel_import', 'att', 'Attendance Excel import', date '2020-01-01')
                on conflict do nothing""");
        UUID plan = Ids.newId();
        ADMIN.update("insert into saas.plan (id, code, name_vi, name_en) values (?, ?, 'Gói', 'Plan')", plan,
                "TEN-" + sfx);
        UUID pv = Ids.newId();
        ADMIN.update("""
                insert into saas.plan_version (id, plan_id, plan_version, modules, limits, valid_from)
                values (?, ?, 1, '["core","hr","att","pay"]', '{"legal_entities":3}', date '2025-01-01')""", pv, plan);
        return pv;
    }

    ResultActions provision(String slug, UUID pv, String leCode) throws Exception {
        return provision(slug, pv, leCode, "SHARED");
    }

    ResultActions provision(String slug, UUID pv, String leCode, String tier) throws Exception {
        return mvc.perform(post("/api/v1/platform/tenants").with(op()).contentType(MediaType.APPLICATION_JSON).content("""
                {"slug":"%s","name":"Công ty %s","tier":"%s",
                 "billingParty":{"buyerTaxCode":"0301234567","buyerName":"Công ty %s","buyerAddress":"Q1, HCM",
                                 "einvoiceEmail":"ketoan@acme.vn"},
                 "legalEntity":{"code":"%s","legalNameVi":"Công ty TNHH %s","taxCode":"0301234567"},
                 "subscription":{"planVersionId":"%s","startDate":"2026-01-01","committedSeats":50,
                                 "modules":[{"code":"core"},{"code":"hr"},{"code":"pay","priceOverride":30000}]},
                 "owner":{"email":"owner@%s.vn","fullName":"Nguyễn Văn A"}}"""
                .formatted(slug, slug, tier, slug, leCode, slug, pv, slug)));
    }

    ResultActions settings(TestUser user, int version, String body) throws Exception {
        return mvc.perform(put("/api/v1/saas/tenant/settings").param("version", String.valueOf(version))
                .with(as(user)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    ResultActions state(UUID tenant, String target, String reason) throws Exception {
        return mvc.perform(post("/api/v1/platform/tenants/" + tenant + "/state").with(op())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"target\":\"%s\",\"reason\":%s}".formatted(target,
                        reason == null ? "null" : "\"" + reason + "\"")));
    }

    ResultActions module(String com, String body) throws Exception {
        return mvc.perform(post(com + "/modules").with(op()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    ResultActions end(String com, String item, String lastDay) throws Exception {
        return mvc.perform(post(com + "/modules/" + item + "/end").with(op()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"lastDay\":\"%s\"}".formatted(lastDay)));
    }

    UUID job(UUID tenant, String queue, String eventType) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into saas.job (tenant_id, id, queue, job_type, payload)
                values (?, ?, ?, 'bus.Deliver', jsonb_build_object('event_type', ?::text))""", tenant, id, queue,
                eventType);
        return id;
    }

    List<UUID> claim(String queue) {
        return ADMIN.queryForList("select id from saas.claim_jobs(?, 'it', 10, 10)", UUID.class, queue);
    }

    static long count(String sql, Object... args) {
        return ADMIN.queryForObject(sql, Long.class, args);
    }
}
