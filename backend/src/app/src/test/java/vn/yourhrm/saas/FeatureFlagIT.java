package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SUPPORT_AGENT;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.toggle.FeatureToggles;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Feature flags and kill-switches (BR-SAAS-009): operators create flags with global / plan / ring / percentage
 * scopes, set tenant and user-group rules, and pull the kill-switch; each change is audited and in force at once on
 * this instance (cache evicted after commit), the tenant sees how each flag stands for it.
 */
class FeatureFlagIT extends IntegrationTest {

    final UUID ops = Ids.newId();

    @Autowired
    FeatureToggles toggles;

    static String sfx() {
        return Ids.newId().toString().substring(24);
    }

    boolean on(TestUser u, String key) throws Exception {
        return TenantContext.callWith(new TenantContext(u.tenantId(), u.userId(), u.identityId().toString(),
                "t", null), () -> toggles.isOn(key));
    }

    TestUser user(UUID tenant, String role) {
        TestUser u = FIX.user(tenant, "ff-" + sfx() + "@test.local");
        FIX.assign(u, FIX.role(tenant, role, false, SaasPermissions.FEATURE_TOGGLE_UPDATE,
                SaasPermissions.RELEASE_NOTICE_VIEW), "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return u;
    }

    @Test
    void flagScopesTenantRulesUserGroupsAndKillSwitch() throws Exception {
        UUID tenant = FIX.tenant("ff-" + sfx());
        UUID other = FIX.tenant("ff-o-" + sfx());
        String roleA = "FF_PILOT_" + sfx().toUpperCase();
        TestUser pilot = user(tenant, roleA);
        TestUser plain = user(tenant, "FF_PLAIN_" + sfx().toUpperCase());
        TestUser outsider = user(other, "FF_O_" + sfx().toUpperCase());
        String key = "pay.ff_" + sfx();

        // only PLATFORM_OPS; a reason is required
        mvc.perform(put("/api/v1/platform/ops/flags").with(asOperator(ops, SUPPORT_AGENT))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/platform/ops/flags").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"" + key + "\",\"module\":\"pay\",\"descriptionVi\":\"Mới\","
                                + "\"descriptionEn\":\"New\"}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("reason-required"));
        mvc.perform(put("/api/v1/platform/ops/flags").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"" + key + "\",\"module\":\"pay\",\"descriptionVi\":\"Mới\","
                                + "\"descriptionEn\":\"New\",\"reason\":\"rollout\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.source").value("DATABASE"));
        assertThat(on(pilot, key)).isFalse();
        assertThat(on(pilot, "pay.unknown_flag")).isFalse();

        // a user-group rule for the tenant: on for the role's holders only, never for another tenant
        mvc.perform(put("/api/v1/platform/ops/flags/" + key + "/tenants/" + tenant).with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"userGroups\":[\"" + roleA + "\"],\"reason\":\"beta\"}"))
                .andExpect(status().isOk());
        assertThat(on(pilot, key)).isTrue();
        assertThat(on(plain, key)).isFalse();
        assertThat(on(outsider, key)).isFalse();
        mvc.perform(get("/api/v1/saas/me/toggles").with(as(pilot)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.toggles[?(@.key=='" + key + "')].reason").value("USER_GROUP"));

        // global on: every tenant, ...
        mvc.perform(put("/api/v1/platform/ops/flags").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"" + key + "\",\"enabledGlobally\":true,\"version\":1,\"reason\":\"GA\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));
        assertThat(on(outsider, key)).isTrue();
        assertThat(on(plain, key)).isTrue();
        // a stale version is refused
        mvc.perform(put("/api/v1/platform/ops/flags").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"" + key + "\",\"enabledGlobally\":false,\"version\":1,\"reason\":\"x\"}"))
                .andExpect(status().isConflict());

        // ... except where the operator forced it off
        mvc.perform(put("/api/v1/platform/ops/flags/" + key + "/tenants/" + other).with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false,\"reason\":\"complaint\"}"))
                .andExpect(status().isOk());
        assertThat(on(outsider, key)).isFalse();
        mvc.perform(delete("/api/v1/platform/ops/flags/" + key + "/tenants/" + other).param("reason", "resolved")
                        .with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isOk());
        assertThat(on(outsider, key)).isTrue();

        // kill-switch: off everywhere at once, back on when released
        mvc.perform(post("/api/v1/platform/ops/flags/" + key + "/kill-switch").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"killed\":true}"))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(post("/api/v1/platform/ops/flags/" + key + "/kill-switch").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"killed\":true,\"reason\":\"P1 incident\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.killed").value(true));
        assertThat(on(pilot, key)).isFalse();
        assertThat(on(outsider, key)).isFalse();
        mvc.perform(get("/api/v1/saas/me/toggles").with(as(plain)))
                .andExpect(jsonPath("$.toggles[?(@.key=='" + key + "')].reason").value("KILLED"));
        mvc.perform(post("/api/v1/platform/ops/flags/" + key + "/kill-switch").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"killed\":false,\"reason\":\"fixed\"}"))
                .andExpect(status().isOk());
        assertThat(on(outsider, key)).isTrue();

        mvc.perform(get("/api/v1/platform/ops/flags/" + key).with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.targets.length()").value(1));
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.platform_audit_event where actor_id = ? and action like 'flag.%'
                   and detail ->> 'flag_key' = ?""", Long.class, ops, key)).isGreaterThanOrEqualTo(6L);
    }

    @Test
    void planAndPercentageScopesAndArchive() throws Exception {
        UUID tenant = FIX.tenant("ff-p-" + sfx());
        TestUser u = user(tenant, "FF_U_" + sfx().toUpperCase());
        String key = "core.ff_" + sfx();
        mvc.perform(put("/api/v1/platform/ops/flags").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"" + key + "\",\"module\":\"core\",\"descriptionVi\":\"A\","
                                + "\"descriptionEn\":\"A\",\"rolloutPercent\":100,\"reason\":\"canary\"}"))
                .andExpect(status().isOk());
        assertThat(on(u, key)).isTrue();
        mvc.perform(get("/api/v1/saas/me/toggles").with(as(u)))
                .andExpect(jsonPath("$.toggles[?(@.key=='" + key + "')].reason").value("PERCENT"));
        mvc.perform(put("/api/v1/platform/ops/flags").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"" + key + "\",\"rolloutPercent\":0,\"plans\":[\"no_such_plan\"],"
                                + "\"version\":1,\"reason\":\"plan only\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.plans[0]").value("NO_SUCH_PLAN"));
        assertThat(on(u, key)).isFalse();
        mvc.perform(put("/api/v1/platform/ops/flags").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"" + key + "\",\"rolloutPercent\":101,\"version\":2,\"reason\":\"x\"}"))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(put("/api/v1/platform/ops/flags").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"" + key + "\",\"status\":\"ARCHIVED\",\"version\":2,\"reason\":\"done\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/saas/me/toggles").with(as(u)))
                .andExpect(jsonPath("$.toggles[?(@.key=='" + key + "')]").isEmpty());
    }
}
