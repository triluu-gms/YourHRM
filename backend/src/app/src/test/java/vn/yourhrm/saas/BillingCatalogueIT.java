package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

/**
 * BR-SAAS-006 plans/editions with versions and BR-SAAS-010 price book, tiers, promotion codes: drafting, publishing
 * (immutable, previous version off sale), migrating a tenant (items and contract prices kept), the default price book
 * and promotion redemptions.
 */
class BillingCatalogueIT extends BillingTestBase {

    static final String CAT = "/api/v1/platform/billing/catalogue";

    @Test
    void aPlanVersionIsDraftedPublishedImmutableAndTenantsAreMigrated() throws Exception {
        String sfx = sfx();
        UUID oldPv = planVersion(sfx);
        UUID tenant = tenant(sfx, oldPv);

        // a new edition with two versions
        ResultActions created = opPost(CAT + "/plans", """
                {"code":"pro-%s","nameVi":"Chuyên nghiệp","nameEn":"Professional"}""".formatted(sfx))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.plan.code").value("PRO-" + sfx.toUpperCase()));
        String planId = read(created, "$.plan.id");
        opPost(CAT + "/plans/" + planId + "/versions", """
                {"modules":["core","hr","pay"],"features":{"feature.pay.net_to_gross":true},
                 "limits":{"employees":500,"legal_entities":5,"storage_gb":50,"api_calls_month":100000},
                 "supportLevel":"PRIORITY","validFrom":"2026-01-01"}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.versions[0].status").value("DRAFT"));
        // one draft at a time
        opPost(CAT + "/plans/" + planId + "/versions", "{}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("draft-exists"));
        String v1 = read(opGet(CAT + "/plans").andExpect(status().isOk()),
                "$[?(@.plan.id == '" + planId + "')].versions[0].id").replaceAll("[\\[\\]\"]", "");
        // rec needs hr; core is mandatory
        opPut(CAT + "/plan-versions/" + v1, "{\"modules\":[\"hr\"]}").andExpect(status().isUnprocessableEntity());
        opPost(CAT + "/plan-versions/" + v1 + "/publish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.versions[0].status").value("PUBLISHED"));
        opPut(CAT + "/plan-versions/" + v1, "{\"supportLevel\":\"PREMIUM\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("plan-version-immutable"));
        assertThatThrownBy(() -> ADMIN.update("update saas.plan_version set limits = '{}' where id = ?::uuid", v1))
                .hasMessageContaining("immutable");

        // v2 copies v1 and replaces it on sale from 2026-07-01
        opPost(CAT + "/plans/" + planId + "/versions", "{\"validFrom\":\"2026-07-01\",\"supportLevel\":\"PREMIUM\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.versions[1].version").value(2))
                .andExpect(jsonPath("$.versions[1].limits").value(org.hamcrest.Matchers.containsString("storage_gb")));
        String v2 = ADMIN.queryForObject("select id::text from saas.plan_version where plan_id = ?::uuid and plan_version = 2",
                String.class, planId);
        opPost(CAT + "/plan-versions/" + v2 + "/publish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.versions[0].validTo").value("2026-07-01"));

        // the tenant moves from its P1 plan to v2 on 2026-08-01, keeping its module items and contract price
        opPost(CAT + "/plan-versions/" + oldPv + "/migrate", """
                {"toVersionId":"%s","effectiveDate":"2026-08-01","tenantIds":["%s"]}""".formatted(v2, tenant))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("MIGRATED"));
        assertThat(ADMIN.queryForObject("""
                select end_date::text from saas.subscription where tenant_id = ? and plan_version_id = ?""",
                String.class, tenant, oldPv)).isEqualTo("2026-07-31");
        UUID newSub = ADMIN.queryForObject("""
                select id from saas.subscription where tenant_id = ? and plan_version_id = ?::uuid""",
                UUID.class, tenant, v2);
        assertThat(ADMIN.queryForList("""
                select item_code || ':' || coalesce(price_override_amount::int::text, '-') from saas.subscription_item
                 where tenant_id = ? and subscription_id = ? order by 1""", String.class, tenant, newSub))
                .containsExactly("core:-", "hr:-", "pay:30000");
        assertThat(count("select count(*) from saas.platform_audit_event where tenant_id = ? and action = 'PLAN_MIGRATED'",
                tenant)).isEqualTo(1);

        // retire v1; drafts only are deleted
        opPost(CAT + "/plan-versions/" + v1 + "/retire", "{\"validTo\":\"2026-12-31\"}").andExpect(status().isOk());
        opDelete(CAT + "/plan-versions/" + v1).andExpect(status().isConflict());
        // the P1 operator list offers published versions only
        String plans = opGet("/api/v1/platform/commercial/plans").andReturn().getResponse().getContentAsString();
        assertThat(plans).contains(v2).doesNotContain(v1);
    }

    /** D-dev1-01: a newer version takes the old one off sale; a tenant on the old one keeps it and renews it. */
    @Test
    void aTenantOnAVersionOffSaleKeepsItAndRenewsIt() throws Exception {
        String sfx = sfx();
        String planId = read(opPost(CAT + "/plans", """
                {"code":"old-%s","nameVi":"Cũ","nameEn":"Old"}""".formatted(sfx)).andExpect(status().isCreated()),
                "$.plan.id");
        opPost(CAT + "/plans/" + planId + "/versions", "{\"modules\":[\"core\",\"hr\",\"pay\"],\"validFrom\":\"2026-01-01\"}")
                .andExpect(status().isCreated());
        String v1 = ADMIN.queryForObject("select id::text from saas.plan_version where plan_id = ?::uuid", String.class,
                planId);
        opPost(CAT + "/plan-versions/" + v1 + "/publish", null).andExpect(status().isOk());
        UUID tenant = tenant(sfx, UUID.fromString(v1));
        opPost(CAT + "/plans/" + planId + "/versions", "{\"validFrom\":\"2026-07-01\"}").andExpect(status().isCreated());
        String v2 = ADMIN.queryForObject("select id::text from saas.plan_version where plan_id = ?::uuid and plan_version = 2",
                String.class, planId);
        opPost(CAT + "/plan-versions/" + v2 + "/publish", null).andExpect(status().isOk());

        // the running subscription is untouched
        assertThat(ADMIN.queryForObject("""
                select plan_version_id::text || '/' || coalesce(end_date::text, 'open') || '/' || status
                  from saas.subscription where tenant_id = ?""", String.class, tenant)).isEqualTo(v1 + "/open/ACTIVE");
        // a new customer cannot buy v1 any more
        UUID other = tenant(sfx() + "x", UUID.fromString(v2), "2026-07-01", false);
        opPost("/api/v1/platform/commercial/tenants/" + other + "/subscriptions",
                "{\"planVersionId\":\"" + v1 + "\",\"startDate\":\"2027-01-01\"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("plan-not-on-sale"));
        // the tenant on v1 renews it for 2027
        opPost("/api/v1/platform/commercial/tenants/" + tenant + "/subscriptions",
                "{\"planVersionId\":\"" + v1 + "\",\"startDate\":\"2027-01-01\",\"endDate\":\"2027-12-31\"}")
                .andExpect(status().isOk());
        assertThat(count("select count(*) from saas.subscription where tenant_id = ? and plan_version_id = ?::uuid "
                + "and start_date = date '2027-01-01'", tenant, v1)).isEqualTo(1);
    }

    @Test
    void priceBooksAreTieredImmutableOnceDefaultAndPromotionsAreRedeemedOncePerTenant() throws Exception {
        String sfx = sfx();
        UUID pv = planVersion(sfx);
        UUID tenant = tenant(sfx, pv);
        ResultActions book = opPost(CAT + "/price-books", """
                {"code":"STD-%s","name":"Bảng giá chuẩn","vatCategory":"EXEMPT","annualDiscountRate":0.1,
                 "validFrom":"2030-01-01","isDefault":false}""".formatted(sfx)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.book.status").value("DRAFT")).andExpect(jsonPath("$.book.vatRate").value(0));
        String bookId = read(book, "$.book.id");
        opPost(CAT + "/price-books/" + bookId + "/publish", null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("empty-price-book"));
        opPost(CAT + "/price-books/" + bookId + "/entries", """
                {"itemCode":"pay","pricingModel":"PEPM_VOLUME","tiers":[{"from":1,"to":100,"unitPrice":30000},
                 {"from":150,"to":null,"unitPrice":25000}]}""").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("invalid-tiers"));
        opPost(CAT + "/price-books/" + bookId + "/entries", """
                {"itemCode":"pay","pricingModel":"PEPM_GRADUATED","minimumMonthly":1000000,
                 "tiers":[{"from":1,"to":100,"unitPrice":30000},{"from":101,"to":null,"unitPrice":25000}]}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.entries[0].tiers.length()").value(2));
        opPost(CAT + "/price-books/" + bookId + "/entries", """
                {"itemCode":"core","pricingModel":"FLAT","unitPrice":500000}""").andExpect(status().isOk())
                .andExpect(jsonPath("$.entries.length()").value(2));
        opPost(CAT + "/price-books/" + bookId + "/publish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.book.status").value("PUBLISHED"));
        opPost(CAT + "/price-books/" + bookId + "/entries", "{\"itemCode\":\"hr\",\"unitPrice\":1}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("price-book-immutable"));
        assertThatThrownBy(() -> ADMIN.update("delete from saas.price_tier where entry_id in "
                + "(select id from saas.price_book_entry where price_book_id = ?::uuid)", bookId))
                .hasMessageContaining("immutable");

        // promotion codes
        opPost(CAT + "/promo-codes", """
                {"code":"tet-%s","description":"Tết","discountType":"PERCENT","discountValue":0.2,
                 "durationMonths":3,"maxRedemptions":1,"validFrom":"2026-01-01"}""".formatted(sfx))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.code").value("TET-" + sfx.toUpperCase()));
        opPost(CAT + "/promo-codes", """
                {"code":"bad-%s","description":"x","discountType":"PERCENT","discountValue":2,"validFrom":"2026-01-01"}"""
                .formatted(sfx)).andExpect(status().isUnprocessableEntity());
        opPost(CAT + "/tenants/" + tenant + "/promotions", "{\"code\":\"tet-%s\",\"day\":\"2026-02-10\"}".formatted(sfx))
                .andExpect(status().isOk()).andExpect(jsonPath("$.validFrom").value("2026-02-10"))
                .andExpect(jsonPath("$.validTo").value("2026-05-10"));
        opPost(CAT + "/tenants/" + tenant + "/promotions", "{\"code\":\"TET-%s\",\"day\":\"2026-02-11\"}".formatted(sfx))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("promo-exhausted"));
        opGet(CAT + "/tenants/" + tenant + "/promotions").andExpect(jsonPath("$.length()").value(1));
    }
}
