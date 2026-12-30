package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-SAAS-017: the dunning job counts from the due date of the oldest unpaid invoice, takes each step of the contract
 * once (missed reminders are recorded but only the latest step e-mails), suspends read-only at D+30 or as the
 * contract says, and never acts twice; the owner still sees the invoices while suspended.
 */
class BillingDunningIT extends BillingTestBase {

    static final String BIL = "/api/v1/platform/billing";

    UUID issuedTenant(String sfx) throws Exception {
        UUID tenant = tenant(sfx, planVersion(sfx));
        priceBook(sfx, tenant);
        YearMonth month = YearMonth.from(today()).minusMonths(1);
        String id = read(opPost(BIL + "/tenants/" + tenant + "/invoices", "{\"day\":\"" + month.atDay(1) + "\"}")
                .andExpect(status().isCreated()), "$.invoice.id");
        opPost(BIL + "/tenants/" + tenant + "/invoices/" + id + "/issue", null).andExpect(status().isOk());
        return tenant;
    }

    @Test
    void stepsAreTakenOnceAndTheStrongestSuspensionApplies() throws Exception {
        String sfx = sfx();
        UUID tenant = issuedTenant(sfx);
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, tenant))
                .isEqualTo("ACTIVE");
        LocalDate today = today();
        ADMIN.update("update saas.invoice set due_date = ? where tenant_id = ?", today.minusDays(31), tenant);

        opPost(BIL + "/dunning-runs", "{\"day\":\"" + today + "\"}").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select state || '_' || suspension_mode from saas.tenant where id = ?",
                String.class, tenant)).isEqualTo("SUSPENDED_READ_ONLY");
        opGet(BIL + "/tenants/" + tenant + "/dunning").andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].stepDay").value(30))
                .andExpect(jsonPath("$[0].outcome").value("DONE"))
                .andExpect(jsonPath("$[1].outcome").value("SKIPPED"));
        // the buyer's accounting e-mail and, from D+15 (D-dev1-13), the Tenant Owner
        assertThat(count("select count(*) from saas.billing_notice where tenant_id = ? and kind = 'DUNNING_SUSPEND_READ_ONLY'",
                tenant)).isEqualTo(1);
        assertThat(count("select count(*) from saas.billing_notice where tenant_id = ? "
                + "and kind = 'DUNNING_OWNER_SUSPEND_READ_ONLY' and to_masked like 'o%'", tenant)).isEqualTo(1);
        assertThat(ADMIN.queryForObject("select dunning_suspended_at is not null from saas.tenant_billing_profile "
                + "where tenant_id = ?", Boolean.class, tenant)).isTrue();

        // the next night takes nothing new
        opPost(BIL + "/dunning-runs", "{\"day\":\"" + today + "\"}").andExpect(status().isOk());
        assertThat(count("select count(*) from saas.dunning_event where tenant_id = ?", tenant)).isEqualTo(3);

        // the suspended owner still sees the invoices
        TestUser owner = owner(tenant);
        asGet(owner, "/api/v1/saas/billing/invoices").andExpect(status().isOk());
        asGet(owner, "/api/v1/saas/billing/overdue").andExpect(status().isOk())
                .andExpect(jsonPath("$.daysOverdue").value(31)).andExpect(jsonPath("$.level").value("READ_ONLY"));

        // the running subscription is PAST_DUE while an invoice is overdue (capabilities kept)
        String standing = "select string_agg(status, ',') from saas.subscription where tenant_id = ?";
        assertThat(ADMIN.queryForObject(standing, String.class, tenant)).isEqualTo("PAST_DUE");
        // paid in full: ACTIVE again at once, the tenant reactivated
        var inv = ADMIN.queryForMap("select id, total_amount - paid_amount as due from saas.invoice where tenant_id = ?",
                tenant);
        opPost(BIL + "/tenants/" + tenant + "/invoices/" + inv.get("id") + "/payments",
                "{\"amount\":" + inv.get("due") + ",\"reference\":\"UNC-1\"}").andExpect(status().isCreated());
        assertThat(ADMIN.queryForObject(standing, String.class, tenant)).isEqualTo("ACTIVE");
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, tenant))
                .isEqualTo("ACTIVE");
        // a PAST_DUE left behind (e.g. the after-commit step failed) is reconciled by the next night
        ADMIN.update("update saas.subscription set status = 'PAST_DUE' where tenant_id = ?", tenant);
        opPost(BIL + "/dunning-runs", "{\"day\":\"" + today + "\"}").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject(standing, String.class, tenant)).isEqualTo("ACTIVE");
    }

    @Test
    void aContractMayLockEarlier() throws Exception {
        String sfx = sfx();
        UUID tenant = issuedTenant(sfx);
        opPut(BIL + "/tenants/" + tenant + "/profile", "{\"dunningSteps\":[{\"day\":3,\"action\":\"SUSPEND_LOCKED\"}]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.effectiveDunningSteps.length()").value(1));
        opPut(BIL + "/tenants/" + tenant + "/profile", "{\"dunningSteps\":[{\"day\":3,\"action\":\"NOPE\"}]}")
                .andExpect(status().isUnprocessableEntity());
        LocalDate today = today();
        ADMIN.update("update saas.invoice set due_date = ? where tenant_id = ?", today.minusDays(2), tenant);
        opPost(BIL + "/dunning-runs", "{\"day\":\"" + today + "\"}").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, tenant))
                .isEqualTo("ACTIVE");
        ADMIN.update("update saas.invoice set due_date = ? where tenant_id = ?", today.minusDays(4), tenant);
        opPost(BIL + "/dunning-runs", "{\"day\":\"" + today + "\"}").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select state || '_' || suspension_mode from saas.tenant where id = ?",
                String.class, tenant)).isEqualTo("SUSPENDED_LOCKED");
    }
}
