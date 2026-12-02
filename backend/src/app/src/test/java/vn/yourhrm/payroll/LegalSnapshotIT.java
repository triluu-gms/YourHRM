package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.legal.RunConfigSnapshotService;
import vn.yourhrm.payroll.internal.application.legal.RunConfigSnapshotService.SealedSnapshot;
import vn.yourhrm.payroll.internal.domain.pit.PitCapKeys;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * US-PAY-024: legal values read from the Legal Parameter Service by effective date for the keys the configuration
 * refers to, and sealed per run in {@code pay.run_config_snapshot} with the pack stamps (deduplicated by hash); a key
 * the pack does not define refuses the snapshot.
 */
class LegalSnapshotIT extends IntegrationTest {

    @Autowired
    RunConfigSnapshotService snapshots;

    record World(UUID tenant, UUID le, TestUser admin) {
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID role = FIX.role(tenant, "PAY_ADMIN", false, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPONENT_UPDATE);
        TestUser admin = FIX.user(tenant, "legal-admin-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        // pack values (meal cap changes on 15/01) and one tenant override (housing)
        TestLegalParameters.defineFrom(tenant, PitCapKeys.MEAL_MONTHLY, LocalDate.of(2026, 1, 1), 730000);
        TestLegalParameters.defineFrom(tenant, PitCapKeys.MEAL_MONTHLY, LocalDate.of(2027, 1, 15), 800000);
        TestLegalParameters.defineFrom(tenant, PitCapKeys.UNIFORM_YEARLY, LocalDate.of(2026, 1, 1), 5000000);
        TestLegalParameters.define(tenant, PitCapKeys.HOUSING_TAXABLE_MAX_PCT, 15);
        // the PIT presets create components whose versions refer to the three cap keys (BR-PAY-003)
        mvc.perform(post("/api/v1/payroll/components/pit-exempt-presets").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"validFrom":"2026-01-01","companyCaps":{"ALW_PHONE":1000000}}"""))
                .andExpect(status().isOk());
        return new World(tenant, le, admin);
    }

    <T> T in(World w, java.util.function.Supplier<T> op) {
        AtomicReference<T> out = new AtomicReference<>();
        TenantContext ctx = new TenantContext(w.tenant(), w.admin().userId(), w.admin().identityId().toString(),
                "it", "vi");
        TenantContext.runWith(ctx, () -> out.set(op.get()));
        return out.get();
    }

    @Test
    void previewReadsEveryReferencedKeyAsOfTheStartAndEndOfThePeriod() throws Exception {
        World w = world("pay-legal-preview");
        String body = mvc.perform(get("/api/v1/payroll/legal-values").with(as(w.admin()))
                        .param("legalEntityId", w.le().toString()).param("from", "2027-01-01")
                        .param("to", "2027-01-31").param("key", "SI.NOT_IN_PACK"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packId").value(TestLegalParameters.PACK_ID.toString()))
                .andExpect(jsonPath("$.keys", contains(PitCapKeys.MEAL_MONTHLY, PitCapKeys.UNIFORM_YEARLY,
                        PitCapKeys.HOUSING_TAXABLE_MAX_PCT, "SI.NOT_IN_PACK")))
                .andExpect(jsonPath("$.missing", contains("SI.NOT_IN_PACK")))
                .andExpect(jsonPath("$.midPeriodChanges", contains(PitCapKeys.MEAL_MONTHLY)))
                .andExpect(jsonPath("$.overridden", contains(PitCapKeys.HOUSING_TAXABLE_MAX_PCT)))
                .andReturn().getResponse().getContentAsString();
        Map<String, Object> meal = JsonPath.read(body, "$.values['" + PitCapKeys.MEAL_MONTHLY + "']");
        assertThat(meal).containsEntry("value", "800000").containsEntry("valueAtStart", "730000");
    }

    @Test
    void sealStoresOneDeduplicatedSnapshotWithThePackStamps() throws Exception {
        World w = world("pay-legal-seal");
        SealedSnapshot jan = in(w, () -> snapshots.seal(w.le(), LocalDate.of(2027, 1, 1),
                LocalDate.of(2027, 1, 31), List.of(), "2027.01"));
        assertThat(jan.created()).isTrue();
        assertThat(jan.legalPackId()).isEqualTo(TestLegalParameters.PACK_ID);
        assertThat(jan.legalPackVersion()).isEqualTo(1);
        assertThat(jan.overrideVersion()).isZero();
        assertThat(jan.componentVersionCount()).isPositive();
        assertThat(jan.midPeriodChanges()).containsExactly(PitCapKeys.MEAL_MONTHLY);
        assertThat(jan.configSha256()).matches("[0-9a-f]{64}");

        // same configuration, same values: the same row (M6)
        SealedSnapshot again = in(w, () -> snapshots.seal(w.le(), LocalDate.of(2027, 1, 1),
                LocalDate.of(2027, 1, 31), List.of(), "2027.01"));
        assertThat(again.created()).isFalse();
        assertThat(again.id()).isEqualTo(jan.id());
        // another period resolves other values: another row
        SealedSnapshot feb = in(w, () -> snapshots.seal(w.le(), LocalDate.of(2027, 2, 1),
                LocalDate.of(2027, 2, 28), List.of(), "2027.02"));
        assertThat(feb.id()).isNotEqualTo(jan.id());
        assertThat(feb.midPeriodChanges()).isEmpty();

        Map<String, Object> row = ADMIN.queryForMap("""
                select legal_pack_id, legal_pack_version, config_version, payload::text as payload
                  from pay.run_config_snapshot where tenant_id = ? and id = ?""", w.tenant(), jan.id());
        assertThat(row.get("legal_pack_id")).isEqualTo(TestLegalParameters.PACK_ID);
        assertThat(row.get("config_version")).isEqualTo("2027.01");
        String payload = (String) row.get("payload");
        assertThat((String) JsonPath.read(payload, "$.format")).isEqualTo(RunConfigSnapshotService.FORMAT);
        assertThat((String) JsonPath.read(payload, "$.legal.values['" + PitCapKeys.MEAL_MONTHLY + "'].value"))
                .isEqualTo("800000");
        assertThat((Boolean) JsonPath.read(payload,
                "$.legal.values['" + PitCapKeys.HOUSING_TAXABLE_MAX_PCT + "'].overridden")).isTrue();
        assertThat((List<?>) JsonPath.read(payload, "$.config.components")).isNotEmpty();
        assertThat(ADMIN.queryForObject("select count(*) from pay.run_config_snapshot where tenant_id = ?",
                Integer.class, w.tenant())).isEqualTo(2);
    }

    @Test
    void aKeyTheLegalPackDoesNotDefineRefusesTheSnapshot() throws Exception {
        World w = world("pay-legal-missing");
        assertThatThrownBy(() -> in(w, () -> snapshots.seal(w.le(), LocalDate.of(2027, 1, 1),
                LocalDate.of(2027, 1, 31), List.of("SI.RATE.EMPLOYEE"), "2027.01")))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    assertThat(((ApiException) e).code()).isEqualTo("legal-parameter-missing");
                    assertThat(((ApiException) e).properties()).containsEntry("keys", List.of("SI.RATE.EMPLOYEE"));
                });
        // a value that starts inside the period is missing on its first day
        TestLegalParameters.defineFrom(w.tenant(), "SI.CAP.MULTIPLIER", LocalDate.of(2027, 1, 10), 20);
        assertThatThrownBy(() -> in(w, () -> snapshots.seal(w.le(), LocalDate.of(2027, 1, 1),
                LocalDate.of(2027, 1, 31), List.of("SI.CAP.MULTIPLIER"), "2027.01")))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("legal-parameter-missing");
        assertThat(ADMIN.queryForObject("select count(*) from pay.run_config_snapshot where tenant_id = ?",
                Integer.class, w.tenant())).isZero();
    }
}
