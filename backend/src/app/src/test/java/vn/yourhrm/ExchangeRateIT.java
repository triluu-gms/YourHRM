package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.core.api.ExchangeRates;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/** BR-CORE-088: exchange-rate table, tenant rates over reference rates, as-of lookup (P-26). */
class ExchangeRateIT extends IntegrationTest {

    private static final UUID GLOBAL = UUID.fromString("00000000-0000-0000-0000-000000000000");

    @Autowired
    ExchangeRates exchangeRates;

    private void currencies() {
        ADMIN.update("""
                insert into core.currency (currency_code, name_vi, name_en, minor_units) values
                  ('VND', 'Đồng Việt Nam', 'Vietnamese dong', 0), ('USD', 'Đô la Mỹ', 'US dollar', 2),
                  ('EUR', 'Euro', 'Euro', 2)
                on conflict do nothing""");
    }

    /** The platform (global) rates are seen by every tenant: remove them so later tests (FxConversionIT) see none. */
    @AfterEach
    void removeGlobalRates() {
        ADMIN.update("delete from core.exchange_rate where tenant_id = ? and source = 'SBV'", GLOBAL);
    }

    @Test
    void maintainsRatesAndAnswersAsOf() throws Exception {
        currencies();
        UUID tenant = FIX.tenant("fx");
        TestUser owner = FIX.owner(tenant);
        UUID role = FIX.role(tenant, "FX_VIEW", false, "core.exchange_rate.view");
        TestUser viewer = FIX.user(tenant, "fx.viewer@test.local");
        FIX.assign(viewer, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        LocalDate d1 = LocalDate.of(2026, 12, 1);
        // a reference rate (platform) on 1 Dec and 10 Dec
        ADMIN.update("""
                insert into core.exchange_rate (tenant_id, from_currency, to_currency, rate_type, rate_date, rate, source)
                values (?, 'USD', 'VND', 'SBV_CENTRAL', ?, 25100.5, 'SBV'), (?, 'USD', 'VND', 'SBV_CENTRAL', ?, 25150, 'SBV')""",
                GLOBAL, d1, GLOBAL, d1.plusDays(9));

        mvc.perform(get("/api/v1/core/exchange-rates/as-of?from=usd&date=2026-12-05").with(as(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rate").value(25100.5))
                .andExpect(jsonPath("$.tenantOverride").value(false));

        // the tenant's own rate on 10 Dec wins over the reference rate of that day
        String body = """
                {"fromCurrency":"USD","toCurrency":"VND","rateType":"SBV_CENTRAL","rateDate":"2026-12-10",
                 "rate":25200.12345678,"source":"Vietcombank","note":"own"}""";
        String created = mvc.perform(post("/api/v1/core/exchange-rates").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.tenantRate").value(true))
                .andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(created, "$.id");
        mvc.perform(post("/api/v1/core/exchange-rates").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("duplicate-rate"));
        mvc.perform(get("/api/v1/core/exchange-rates/as-of?from=USD&date=2026-12-15").with(as(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rate").value(25200.12345678))
                .andExpect(jsonPath("$.tenantOverride").value(true));
        // stale and missing
        mvc.perform(get("/api/v1/core/exchange-rates/as-of?from=USD&date=2026-12-31&maxAgeDays=7").with(as(viewer)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("stale-rate"));
        mvc.perform(get("/api/v1/core/exchange-rates/as-of?from=EUR&date=2026-12-31").with(as(viewer)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("no-rate"));

        // validation
        mvc.perform(post("/api/v1/core/exchange-rates").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fromCurrency":"USD","toCurrency":"USD","rateType":"SBV_CENTRAL","rateDate":"2026-12-10","rate":1}"""))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/api/v1/core/exchange-rates").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fromCurrency":"USD","toCurrency":"VND","rateType":"BLACK_MARKET","rateDate":"2026-12-10","rate":1}"""))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/api/v1/core/exchange-rates").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fromCurrency":"XYZ","toCurrency":"VND","rateType":"SBV_CENTRAL","rateDate":"2026-12-10","rate":1}"""))
                .andExpect(status().isUnprocessableEntity());

        // viewer cannot write; the reference rates cannot be changed by a tenant
        mvc.perform(post("/api/v1/core/exchange-rates").with(as(viewer)).contentType(MediaType.APPLICATION_JSON)
                .content(body.replace("2026-12-10", "2026-12-11"))).andExpect(status().isForbidden());
        UUID globalId = ADMIN.queryForObject("select id from core.exchange_rate where tenant_id = ? and rate_date = ?",
                UUID.class, GLOBAL, d1);
        mvc.perform(delete("/api/v1/core/exchange-rates/" + globalId).with(as(owner)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("reference-rate"));

        // update + list + row audit
        mvc.perform(put("/api/v1/core/exchange-rates/" + id).with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rate\":25210,\"source\":\"Vietcombank\",\"note\":\"fixed\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rate").value(25210));
        mvc.perform(get("/api/v1/core/exchange-rates?from=USD").with(as(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].tenantRate").value(true));
        mvc.perform(get("/api/v1/core/exchange-rates?tenantOnly=true").with(as(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and object_type = 'exchange_rate'""",
                Long.class, tenant)).isEqualTo(2L);

        // the Java API (P-26) other modules call
        var rate = TenantContext.callWith(new TenantContext(tenant, null, "test", null, null),
                () -> exchangeRates.rateAsOf("USD", "VND", ExchangeRates.SBV_CENTRAL, d1.plusDays(20)));
        assertThat(rate).get().satisfies(r -> assertThat(r.rate()).isEqualByComparingTo(new BigDecimal("25210")));

        // another tenant sees only the reference rate
        UUID other = FIX.tenant("fx-other");
        TestUser otherOwner = FIX.owner(other);
        mvc.perform(get("/api/v1/core/exchange-rates/as-of?from=USD&date=2026-12-15").with(as(otherOwner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rate").value(25150));

        mvc.perform(delete("/api/v1/core/exchange-rates/" + id).with(as(owner))).andExpect(status().isNoContent());
    }
}
