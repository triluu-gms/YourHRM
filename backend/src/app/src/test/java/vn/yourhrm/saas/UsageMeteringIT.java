package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-SAAS-013: the daily metering job measures every live tenant through the metric sources (Core: active users,
 * document storage; SaaS: e-mails sent), re-measuring replaces the day, and the Tenant Owner and the operator see the
 * month summary with the billable headcount next to it.
 */
class UsageMeteringIT extends BillingTestBase {

    @Test
    void theDailyJobMetersEveryLiveTenantAndTheOwnerSeesTheMonth() throws Exception {
        String sfx = sfx();
        UUID tenant = tenant(sfx, planVersion(sfx));
        LocalDate day = LocalDate.now().withDayOfMonth(1);
        YearMonth month = YearMonth.from(day);
        UUID le = ADMIN.queryForObject("select id from core.legal_entity where tenant_id = ?", UUID.class, tenant);
        // a document of 1.5 GB and a month-end billable headcount from People's snapshot
        ADMIN.update("""
                insert into saas.usage_record (tenant_id, usage_month, measured_on, metric_code, module_code, legal_entity_id,
                       quantity, source)
                values (?, ?, ?, 'BILLABLE_PERSON', 'pay', ?, 37, 'SNAPSHOT_JOB')""",
                tenant, month.atDay(1), month.atEndOfMonth(), le);

        // the integration slice's counters (Dev4): 120 + 5 public API calls, 2 SMS and 1 ZNS handed to the provider;
        // a queued, a suppressed and a failed SMS are not billed
        String clientId = "yhk_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 24);
        UUID apiClient = ADMIN.queryForObject("""
                insert into saas.api_client (tenant_id, name, kind, client_id, secret_bidx, secret_last4, scopes)
                values (?, 'ERP', 'API_KEY', ?, repeat('a', 64), 'aaaa', '{employees:read}') returning id""",
                UUID.class, tenant, clientId);
        ADMIN.update("insert into saas.api_usage (tenant_id, api_client_id, usage_date, requests, throttled)"
                + " values (?, ?, ?, 125, 7), (?, ?, ? - 1, 999, 0)", tenant, apiClient, day, tenant, apiClient, day);
        java.sql.Timestamp noon = java.sql.Timestamp.from(day.atTime(12, 0).atZone(java.time.ZoneId.of(
                "Asia/Ho_Chi_Minh")).toInstant());
        ADMIN.update("""
                insert into saas.message (tenant_id, channel, status, suppressed_reason, sent_at) values
                  (?, 'SMS', 'SENT', null, ?), (?, 'SMS', 'DELIVERED', null, ?), (?, 'ZALO_ZNS', 'DELIVERED', null, ?),
                  (?, 'SMS', 'FAILED', null, ?), (?, 'SMS', 'SUPPRESSED', 'NO_PHONE', null)""",
                tenant, noon, tenant, noon, tenant, noon, tenant, noon, tenant);

        String run = mvc.perform(MockMvcRequestBuilders.post("/api/v1/platform/billing/usage/metering-runs")
                        .with(asOperator(sales, PLATFORM_OPS)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"day\":\"" + day + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.errors.length()").value(0))
                .andReturn().getResponse().getContentAsString();
        assertThat(run).contains("\"tenants\"");
        assertThat(ADMIN.queryForList("""
                select metric_code from saas.usage_record where tenant_id = ? and measured_on = ? and source = 'SNAPSHOT_JOB'
                 order by 1""", String.class, tenant, day)).contains("ACTIVE_ACCOUNTS", "EMAIL_SENT", "STORAGE_GB");
        assertThat(ADMIN.queryForList("""
                select metric_code || '=' || quantity::int from saas.usage_record where tenant_id = ? and measured_on = ?
                   and metric_code in ('API_CALL', 'SMS_SENT', 'ZNS_SENT') order by 1""", String.class, tenant, day))
                .containsExactly("API_CALL=125", "SMS_SENT=2", "ZNS_SENT=1");
        assertThat(ADMIN.queryForObject("""
                select quantity::int from saas.usage_record where tenant_id = ? and measured_on = ? and metric_code = 'ACTIVE_ACCOUNTS'""",
                Integer.class, tenant, day)).isGreaterThanOrEqualTo(0);

        // measuring the same day again replaces, never duplicates
        mvc.perform(MockMvcRequestBuilders.post("/api/v1/platform/billing/usage/metering-runs")
                .with(asOperator(sales, PLATFORM_OPS)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"day\":\"" + day + "\"}")).andExpect(status().isOk());
        assertThat(count("""
                select count(*) from saas.usage_record where tenant_id = ? and measured_on = ? and metric_code = 'ACTIVE_ACCOUNTS'""",
                tenant, day)).isEqualTo(1);

        TestUser owner = owner(tenant);
        asGet(owner, "/api/v1/saas/billing/usage?month=" + month).andExpect(status().isOk())
                .andExpect(jsonPath("$.metrics[?(@.metric == 'BILLABLE_PERSON')].total").value(37))
                .andExpect(jsonPath("$.metrics[?(@.metric == 'BILLABLE_PERSON')].byModule.pay").value(37))
                .andExpect(jsonPath("$.metrics[?(@.metric == 'ACTIVE_ACCOUNTS')].gauge").value(true))
                .andExpect(jsonPath("$.metrics[?(@.metric == 'EMAIL_SENT')].gauge").value(false));
        opGet("/api/v1/platform/billing/usage/tenants/" + tenant + "?month=" + month).andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(tenant.toString()));

        // another tenant's user never sees these rows (RLS)
        UUID other = FIX.tenant("bil-other");
        TestUser stranger = FIX.user(other, "bill-" + sfx);
        FIX.assign(stranger, FIX.role(other, "BILL_" + sfx, false, "saas.billing.view"), "TENANT",
                java.util.List.of(), true, vn.yourhrm.support.TestFixtures.EPOCH, null);
        asGet(stranger, "/api/v1/saas/billing/usage?month=" + month).andExpect(status().isOk())
                .andExpect(jsonPath("$.metrics.length()").value(0));
    }
}
