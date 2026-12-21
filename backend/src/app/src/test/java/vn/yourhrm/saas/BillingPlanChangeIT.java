package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-SAAS-011: the Tenant Owner previews and applies a plan change. An upgrade starts today and the current period
 * bills both plans by day (the prorated difference is shown first); a downgrade waits for the next period; kept
 * modules keep their contract price. BR-SAAS-010: the owner applies a promotion code. Without
 * {@code saas.billing.update} no change is possible.
 */
class BillingPlanChangeIT extends BillingTestBase {

    @Test
    void anUpgradeIsProratedFromTodayAndADowngradeWaitsForTheNextPeriod() throws Exception {
        String sfx = sfx();
        UUID pv = planVersion(sfx);
        UUID tenant = tenant(sfx, pv);
        priceBook(sfx, tenant);
        UUID pro = otherPlanVersion("PRO-" + sfx, "[\"core\",\"hr\",\"att\",\"pay\"]");
        UUID lite = otherPlanVersion("LITE-" + sfx, "[\"core\",\"hr\"]");
        TestUser owner = owner(tenant);
        LocalDate today = today();

        asGet(owner, "/api/v1/saas/billing/subscription").andExpect(status().isOk())
                .andExpect(jsonPath("$.current.planVersionId").value(pv.toString()))
                .andExpect(jsonPath("$.items.length()").value(3));

        ResultActions preview = asPost(owner, "/api/v1/saas/billing/plan-change/preview",
                "{\"planVersionId\":\"" + pro + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("UPGRADE"))
                .andExpect(jsonPath("$.effectiveDate").value(today.toString()));
        // att (50 committed seats x 10k) is added for the rest of the month
        BigDecimal diff = new BigDecimal(read(preview, "$.proratedDifference"));
        assertThat(diff).isPositive().isLessThanOrEqualTo(new BigDecimal("540000"));
        assertThat(new BigDecimal(read(preview, "$.monthlyAfter")).subtract(new BigDecimal(read(preview, "$.monthlyBefore"))))
                .isEqualByComparingTo("500000");
        // nothing changed by the preview
        assertThat(count("select count(*) from saas.subscription where tenant_id = ?", tenant)).isEqualTo(1);

        asPost(owner, "/api/v1/saas/billing/plan-change", "{\"planVersionId\":\"" + pro + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("UPGRADE"));
        assertThat(selfServiceAudits("PLAN_CHANGED", tenant, owner.userId())).isEqualTo(1);
        UUID newSub = ADMIN.queryForObject("""
                select id from saas.subscription where tenant_id = ? and plan_version_id = ? and status = 'ACTIVE'""",
                UUID.class, tenant, pro);
        assertThat(ADMIN.queryForObject("select start_date from saas.subscription where id = ?", LocalDate.class,
                newSub)).isEqualTo(today);
        assertThat(ADMIN.queryForList("""
                select item_code || ':' || coalesce(price_override_amount::int::text, '-') from saas.subscription_item
                 where tenant_id = ? and subscription_id = ? order by 1""", String.class, tenant, newSub))
                .containsExactly("att:-", "core:-", "hr:-", "pay:30000");
        assertThat(ADMIN.queryForObject("select price_book_id is not null from saas.subscription where id = ?",
                Boolean.class, newSub)).isTrue();
        assertThat(count("select count(*) from saas.platform_audit_event where tenant_id = ? and action = 'PLAN_CHANGED'",
                tenant)).isEqualTo(1);

        // a downgrade takes effect at the start of the next monthly period
        asPost(owner, "/api/v1/saas/billing/plan-change/preview", "{\"planVersionId\":\"" + lite + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("DOWNGRADE"))
                .andExpect(jsonPath("$.effectiveDate").value(today.withDayOfMonth(1).plusMonths(1).toString()));
        asPost(owner, "/api/v1/saas/billing/plan-change/preview", "{\"planVersionId\":\"" + pro + "\"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("no-change"));

        // a user who may only view cannot change the plan
        TestUser viewer = FIX.user(tenant, "viewer-" + sfx);
        FIX.assign(viewer, FIX.role(tenant, "BILLVIEW_" + sfx, false, "saas.billing.view"), "TENANT", List.of(), true,
                TestFixtures.EPOCH, null);
        asPost(viewer, "/api/v1/saas/billing/plan-change", "{\"planVersionId\":\"" + lite + "\"}")
                .andExpect(status().isForbidden());

        // the owner applies a promotion code
        opPost("/api/v1/platform/billing/catalogue/promo-codes", """
                {"code":"own-%s","description":"Chào mừng","discountType":"PERCENT","discountValue":0.1,
                 "durationMonths":2,"validFrom":"2025-01-01"}""".formatted(sfx)).andExpect(status().isCreated());
        asPost(owner, "/api/v1/saas/billing/promotions", "{\"code\":\"own-" + sfx + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OWN-" + sfx.toUpperCase()));
        asGet(owner, "/api/v1/saas/billing/subscription").andExpect(jsonPath("$.promotions.length()").value(1));
        assertThat(selfServiceAudits("PROMO_CODE_REDEEMED", tenant, owner.userId())).isEqualTo(1);
    }

    /** D-dev1-12: taking anything away is never an upgrade; adding and removing modules is split. */
    @Test
    void aChangeThatAddsAndRemovesModulesIsSplitAndALowerLimitIsADowngrade() throws Exception {
        String sfx = sfx();
        UUID tenant = tenant(sfx, planVersion(sfx));
        priceBook(sfx, tenant);
        TestUser owner = owner(tenant);
        LocalDate today = today();
        LocalDate periodEnd = today.withDayOfMonth(1).plusMonths(1);

        // same modules, more expensive is impossible here, but one limit lower: a downgrade at the period end
        UUID fewerPlan = vn.yourhrm.shared.common.id.Ids.newId();
        ADMIN.update("insert into saas.plan (id, code, name_vi, name_en) values (?, ?, 'Ít', 'Fewer')", fewerPlan,
                "FEWER-" + sfx);
        UUID fewer = vn.yourhrm.shared.common.id.Ids.newId();
        ADMIN.update("""
                insert into saas.plan_version (id, plan_id, plan_version, modules, limits, valid_from)
                values (?, ?, 1, '["core","hr","att","pay"]', '{"legal_entities":1}', date '2025-01-01')""",
                fewer, fewerPlan);
        asPost(owner, "/api/v1/saas/billing/plan-change/preview", "{\"planVersionId\":\"" + fewer + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("DOWNGRADE"))
                .andExpect(jsonPath("$.reductions[0]").value("limit.legal_entities"))
                .andExpect(jsonPath("$.effectiveDate").value(periodEnd.toString()));

        // adds rec, removes att and pay: rec from today, pay (contract price) runs on until the period ends
        UUID mix = otherPlanVersion("MIX-" + sfx, "[\"core\",\"hr\",\"rec\"]");
        asPost(owner, "/api/v1/saas/billing/plan-change", "{\"planVersionId\":\"" + mix + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("MIXED"))
                .andExpect(jsonPath("$.effectiveDate").value(today.toString()))
                .andExpect(jsonPath("$.reductionsEffectiveDate").value(periodEnd.toString()));
        UUID newSub = ADMIN.queryForObject("select id from saas.subscription where tenant_id = ? and plan_version_id = ?",
                UUID.class, tenant, mix);
        assertThat(ADMIN.queryForList("""
                select item_code || ':' || coalesce(price_override_amount::int::text, '-') || ':'
                       || coalesce(end_date::text, 'open') from saas.subscription_item
                 where tenant_id = ? and subscription_id = ? order by 1""", String.class, tenant, newSub))
                .containsExactly("core:-:open", "hr:-:open", "pay:30000:" + periodEnd.minusDays(1), "rec:-:open");
    }
}
