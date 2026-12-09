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

    static void entitlement(UUID tenant, UUID le, String key, boolean enabled, String limit, String source) {
        ADMIN.update("""
                insert into saas.entitlement (tenant_id, id, legal_entity_id, feature_key, is_enabled, limit_value,
                       source, valid_from)
                values (?, ?, ?, ?, ?, cast(? as numeric), ?, date '2026-02-01')""",
                tenant, Ids.newId(), le, key, enabled, limit, source);
    }
}
