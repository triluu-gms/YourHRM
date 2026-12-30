package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.saas.internal.application.entitlement.EntitlementService;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.entitlement.Entitlements.Access;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * The entitlement resolver (BR-SAAS-008/091, R2-18): the current subscription's plan version gives modules, features
 * and limits; tenant-wide and legal-entity {@code saas.entitlement} rows replace them; baseline capabilities stay on
 * whatever an override says; another tenant sees none of it. Entitlement rows are row-audited.
 */
class EntitlementIT extends IntegrationTest {

    static final String BASELINE = "baseline.it_saas";

    @Autowired
    EntitlementService entitlements;

    @Test
    void planEntitlementsBaselineAndIsolation() throws Exception {
        String suffix = Ids.newId().toString().substring(24);
        UUID tenant = FIX.tenant("ent-" + suffix);
        UUID le = FIX.legalEntity(tenant, "LE-" + suffix);
        TestUser owner = FIX.owner(tenant);
        TestUser otherOwner = FIX.owner(FIX.tenant("ent-other-" + suffix));

        ADMIN.update("""
                insert into saas.baseline_capability (feature_key, owner_module, description, valid_from)
                values (?, 'saas', 'IT baseline', date '2020-01-01') on conflict do nothing""", BASELINE);
        UUID plan = Ids.newId();
        ADMIN.update("insert into saas.plan (id, code, name_vi, name_en) values (?, ?, 'Gói IT', 'IT plan')",
                plan, "IT-" + suffix);
        UUID planVersion = Ids.newId();
        ADMIN.update("""
                insert into saas.plan_version (id, plan_id, plan_version, modules, features, limits, valid_from)
                values (?, ?, 1, '["core","hr","pay"]', '{"feature.pay.net_to_gross":false,"feature.att.geo":true}',
                        '{"legal_entities":2,"api_rpm":600}', date '2026-01-01')""", planVersion, plan);

        // before any subscription: only the baseline
        mvc.perform(get("/api/v1/saas/me/capabilities").with(as(owner)).param("asOf", "2026-03-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plan").doesNotExist())
                .andExpect(jsonPath("$.modules.length()").value(0))
                .andExpect(jsonPath("$.features[?(@.key == '%s')].source".formatted(BASELINE)).value("BASELINE"));

        ADMIN.update("""
                insert into saas.subscription (tenant_id, id, plan_version_id, billing_cycle, start_date, status)
                values (?, ?, ?, 'MONTHLY', date '2026-02-01', 'ACTIVE')""", tenant, Ids.newId(), planVersion);
        entitlement(tenant, null, "feature.pay.net_to_gross", true, null, "ADDON");
        entitlement(tenant, null, "limit.legal_entities", true, "3", "ADDON");
        entitlement(tenant, le, "module.pay", false, null, "OVERRIDE");
        entitlement(tenant, null, BASELINE, false, null, "OVERRIDE");   // cannot take a baseline away

        mvc.perform(get("/api/v1/saas/me/capabilities").with(as(owner)).param("asOf", "2026-03-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plan.version").value(1))
                .andExpect(jsonPath("$.plan.subscriptionStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.modules").value(Matchers.contains("core", "hr", "pay")))
                .andExpect(jsonPath("$.features[?(@.key == 'feature.pay.net_to_gross')].enabled").value(true))
                .andExpect(jsonPath("$.features[?(@.key == 'feature.pay.net_to_gross')].source").value("ADDON"))
                .andExpect(jsonPath("$.features[?(@.key == 'feature.att.geo')].source").value("PLAN"))
                .andExpect(jsonPath("$.features[?(@.key == '%s')].enabled".formatted(BASELINE)).value(true))
                .andExpect(jsonPath("$.limits['limit.legal_entities']").value(3))
                .andExpect(jsonPath("$.limits['limit.api_rpm']").value(600));
        // a legal entity without payroll
        mvc.perform(get("/api/v1/saas/me/capabilities").with(as(owner))
                        .param("asOf", "2026-03-01").param("legalEntityId", le.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").value(Matchers.contains("core", "hr")))
                .andExpect(jsonPath("$.features[?(@.key == 'module.pay')].source").value("OVERRIDE"));
        // before the subscription started
        mvc.perform(get("/api/v1/saas/me/capabilities").with(as(owner)).param("asOf", "2026-01-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plan").doesNotExist());

        // the backend reads the same answer (TenantLimits); the other tenant has bought nothing
        BigDecimal max = TenantContext.callWith(new TenantContext(tenant, owner.userId(),
                owner.identityId().toString(), "ent-it", null),
                () -> entitlements.capabilities(null, java.time.LocalDate.of(2026, 3, 1))
                        .limit("limit.legal_entities").orElseThrow());
        assertThat(max).isEqualByComparingTo("3");
        mvc.perform(get("/api/v1/saas/me/capabilities").with(as(otherOwner)).param("asOf", "2026-03-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plan").doesNotExist())
                .andExpect(jsonPath("$.limits.length()").value(0));

        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event
                 where tenant_id = ? and object_schema = 'saas' and object_type in ('entitlement', 'subscription')""",
                Integer.class, tenant)).isEqualTo(5);
    }

    @Test
    void anEndedModuleOrAddOnIsReadOnlyAndANeverBoughtOneIsNot() throws Exception {
        String suffix = Ids.newId().toString().substring(24);
        UUID tenant = FIX.tenant("ent-ro-" + suffix);
        TestUser owner = FIX.owner(tenant);
        UUID plan = Ids.newId();
        ADMIN.update("insert into saas.plan (id, code, name_vi, name_en) values (?, ?, 'Gói IT', 'IT plan')",
                plan, "ITRO-" + suffix);
        UUID planVersion = Ids.newId();
        ADMIN.update("""
                insert into saas.plan_version (id, plan_id, plan_version, modules, valid_from)
                values (?, ?, 1, '["core","hr","att","pay"]', date '2021-01-01')""", planVersion, plan);
        UUID sub = Ids.newId();
        ADMIN.update("""
                insert into saas.subscription (tenant_id, id, plan_version_id, billing_cycle, start_date, status)
                values (?, ?, ?, 'MONTHLY', date '2021-01-01', 'ACTIVE')""", tenant, sub, planVersion);
        // module items replace the plan's list: hr runs, pay ended, att was never subscribed
        item(tenant, sub, "core", "2021-01-01", null);
        item(tenant, sub, "hr", "2021-01-01", null);
        item(tenant, sub, "pay", "2021-01-01", "2021-06-30");
        ADMIN.update("""
                insert into saas.entitlement (tenant_id, id, feature_key, is_enabled, source, valid_from, valid_to)
                values (?, ?, 'feature.pay.net_to_gross', true, 'ADDON', date '2021-01-01', date '2021-07-01')""",
                tenant, Ids.newId());

        TenantContext ctx = new TenantContext(tenant, owner.userId(), owner.identityId().toString(), "ent-it", null);
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("module.hr", null))).isEqualTo(Access.ENABLED);
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("module.pay", null)))
                .isEqualTo(Access.READ_ONLY);
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("feature.pay.net_to_gross", null)))
                .isEqualTo(Access.READ_ONLY);
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("module.att", null))).isEqualTo(Access.NONE);
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("module.rec", null))).isEqualTo(Access.NONE);
    }

    @Test
    void aModuleBoughtForOneLegalEntityIsCheckedForTheLegalEntityTheRequestNames() throws Exception {
        String suffix = Ids.newId().toString().substring(24);
        UUID tenant = FIX.tenant("ent-le-" + suffix);
        TestUser owner = FIX.owner(tenant);
        UUID plan = Ids.newId();
        ADMIN.update("insert into saas.plan (id, code, name_vi, name_en) values (?, ?, 'Gói IT', 'IT plan')",
                plan, "ITLE-" + suffix);
        UUID planVersion = Ids.newId();
        ADMIN.update("""
                insert into saas.plan_version (id, plan_id, plan_version, modules, valid_from)
                values (?, ?, 1, '["core","hr","att"]', date '2021-01-01')""", planVersion, plan);
        ADMIN.update("""
                insert into saas.subscription (tenant_id, id, plan_version_id, billing_cycle, start_date, status)
                values (?, ?, ?, 'MONTHLY', date '2021-01-01', 'ACTIVE')""", tenant, Ids.newId(), planVersion);
        UUID leA = Ids.newId();
        UUID leB = Ids.newId();
        entitlement(tenant, leA, "module.pay", true, null, "ADDON");      // payroll bought for A only
        entitlement(tenant, leB, "module.att", false, null, "OVERRIDE");  // T&A switched off for B

        TenantContext ctx = new TenantContext(tenant, owner.userId(), owner.identityId().toString(), "ent-it", null);
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("module.pay", leA))).isEqualTo(Access.ENABLED);
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("module.pay", leB))).isEqualTo(Access.NONE);
        // a request that names no legal entity: on for at least one
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("module.pay", null))).isEqualTo(Access.ENABLED);
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("module.att", leA))).isEqualTo(Access.ENABLED);
        // switched off for B: B's (absent) T&A data stays readable, changes are refused
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("module.att", leB)))
                .isEqualTo(Access.READ_ONLY);
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("module.att", null))).isEqualTo(Access.ENABLED);
        assertThat(TenantContext.callWith(ctx, () -> entitlements.access("module.rec", leA))).isEqualTo(Access.NONE);
    }

    static void item(UUID tenant, UUID sub, String code, String from, String to) {
        ADMIN.update("""
                insert into saas.subscription_item (tenant_id, id, subscription_id, item_code, quantity_basis, start_date,
                                                    end_date)
                values (?, ?, ?, ?, 'PEPM', cast(? as date), cast(? as date))""",
                tenant, Ids.newId(), sub, code, from, to);
    }

    static void entitlement(UUID tenant, UUID le, String key, boolean enabled, String limit, String source) {
        ADMIN.update("""
                insert into saas.entitlement (tenant_id, id, legal_entity_id, feature_key, is_enabled, limit_value,
                       source, valid_from)
                values (?, ?, ?, ?, ?, cast(? as numeric), ?, date '2026-02-01')""",
                tenant, Ids.newId(), le, key, enabled, limit, source);
    }
}
