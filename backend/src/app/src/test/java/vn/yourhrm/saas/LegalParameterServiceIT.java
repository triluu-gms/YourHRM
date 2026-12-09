package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.legal.LegalParameterResolver;
import vn.yourhrm.saas.internal.application.legal.SaasLegalParameters;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.legal.LegalPackStore;
import vn.yourhrm.saas.internal.infra.legal.OverrideStore;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * The Legal Parameter Service of SaaS (ADR-0010 / 0025, BR-SAAS-032, US-SAAS-034): values from the current published
 * pack with their effective history, MAP rows (inline and in {@code legal_param_table_row}), tenant overrides drafted
 * through the API, checked against FLOOR, approved through the Core workflow, resolved at the most specific scope and
 * kept within a statute that later moves; tenants never see each other's overrides.
 *
 * <p>The packs are global: this class is the only one that publishes {@code VN} packs in the test database (the
 * other tests use the {@code TestLegalParameters} stand-in, {@code yhrm.saas.lps.enabled=false}).
 */
class LegalParameterServiceIT extends IntegrationTest {

    static final String MIN_WAGE = "IT.SAAS.MIN_WAGE";
    static final String RATE = "IT.SAAS.RATE";
    static final String REGION_MAP = "IT.SAAS.REGION_MAP";
    static final String FLAG = "IT.SAAS.FLAG";

    @Autowired
    LegalPackStore packStore;

    @Autowired
    OverrideStore overrideStore;

    @Autowired
    @Qualifier(SaasDb.TX)
    PlatformTransactionManager saasTx;

    @Test
    void packValuesOverridesApprovalAndIsolation() throws Exception {
        definitions();
        UUID v1 = pack(100, "IT pack 100");
        value(v1, MIN_WAGE, "2025-01-01", "2026-01-01", "4960000", null, null);
        value(v1, MIN_WAGE, "2026-01-01", null, "5310000", null, null);
        value(v1, RATE, "2025-01-01", null, "0.080", null, null);
        value(v1, FLAG, "2025-01-01", null, null, "false", null);
        UUID map = value(v1, REGION_MAP, "2025-01-01", null, null, null, "{}");
        ADMIN.update("insert into saas.legal_param_table_row (value_id, row_key, row_value) values (?, ?, cast(? as jsonb))",
                map, "79001", "{\"region\":\"I\"}");
        ADMIN.update("insert into saas.legal_param_table_row (value_id, row_key, row_value) values (?, ?, cast(? as jsonb))",
                map, "01001", "{\"region\":\"I\"}");
        publish(v1);

        String suffix = Ids.newId().toString().substring(24);
        UUID tenant = FIX.tenant("lps-" + suffix);
        UUID le = FIX.legalEntity(tenant, "LE-" + suffix);
        UUID loc = FIX.location(tenant, le, "LOC-" + suffix);
        TestUser owner = FIX.owner(tenant);
        TestUser hr = FIX.user(tenant, "lps-hr-" + suffix + "@test.local");
        FIX.assign(hr, FIX.role(tenant, "LPS_ADMIN", false, SaasPermissions.LEGAL_PARAM_VIEW,
                SaasPermissions.LEGAL_PARAM_OVERRIDE), "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID other = FIX.tenant("lps-other-" + suffix);
        TestUser otherOwner = FIX.owner(other);
        TestUser otherHr = FIX.user(other, "lps-other-hr-" + suffix + "@test.local");
        FIX.assign(otherHr, FIX.role(other, "LPS_ADMIN", false, SaasPermissions.LEGAL_PARAM_VIEW,
                SaasPermissions.LEGAL_PARAM_OVERRIDE), "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        LegalParameters lps = new SaasLegalParameters(new LegalParameterResolver(packStore, overrideStore, saasTx,
                Duration.ZERO));
        LocalDate june25 = LocalDate.of(2025, 6, 1);
        LocalDate march26 = LocalDate.of(2026, 3, 1);

        // pack values with their effective history; exact decimals; BOOL; unknown key fails closed
        var w25 = in(owner, () -> lps.value(MIN_WAGE, Scope.tenant(), june25)).orElseThrow();
        assertThat(w25.asDecimal()).isEqualByComparingTo("4960000");
        assertThat(w25.packVersion()).isEqualTo(100);
        assertThat(w25.packId()).isEqualTo(v1);
        assertThat(w25.overridden()).isFalse();
        assertThat(in(owner, () -> lps.value(MIN_WAGE, Scope.tenant(), march26)).orElseThrow().asDecimal())
                .isEqualByComparingTo("5310000");
        assertThat(in(owner, () -> lps.value(RATE, Scope.tenant(), march26)).orElseThrow().value())
                .isEqualTo(new BigDecimal("0.08"));
        assertThat(in(owner, () -> lps.value(FLAG, Scope.tenant(), march26)).orElseThrow().value()).isEqualTo(false);
        assertThat(in(owner, () -> lps.value(MIN_WAGE, Scope.tenant(), LocalDate.of(2024, 12, 31)))).isEmpty();
        assertThat(in(owner, () -> lps.value("IT.SAAS.UNKNOWN", Scope.tenant(), march26))).isEmpty();
        assertThat(in(owner, () -> lps.mapEntry(REGION_MAP, "79001", Scope.tenant(), march26)).orElseThrow().value())
                .isEqualTo(Map.of("region", "I"));
        assertThat(in(owner, () -> lps.mapEntry(REGION_MAP, "99999", Scope.tenant(), march26))).isEmpty();
        assertThat(in(owner, () -> lps.keys(Scope.tenant(), march26))).contains(MIN_WAGE, RATE, REGION_MAP, FLAG);

        // overrides: a key the law does not let a company change, a FLOOR undercut and a too specific scope are refused
        String lines = """
                {"lines":[{"key":"%s","validFrom":"2026-01-01","value":0.07,"justification":"cheaper"}]}"""
                .formatted(RATE);
        mvc.perform(post("/api/v1/saas/legal-parameters/override-sets").with(as(hr))
                        .contentType(MediaType.APPLICATION_JSON).content(lines))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-override"));
        mvc.perform(post("/api/v1/saas/legal-parameters/override-sets").with(as(hr))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"lines":[{"key":"%s","legalEntityId":"%s","validFrom":"2025-06-01","value":5000000,
                                           "justification":"collective agreement"}]}""".formatted(MIN_WAGE, le)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("override-out-of-bounds"))
                .andExpect(jsonPath("$.violations[0].reason").value("BELOW_FLOOR"));
        mvc.perform(post("/api/v1/saas/legal-parameters/override-sets").with(as(hr))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"lines":[{"key":"%s","legalEntityId":"%s","locationId":"%s","validFrom":"2026-01-01",
                                           "value":true,"justification":"x"}]}""".formatted(FLAG, le, loc)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errors['lines[0]'].code").value("override-scope-not-allowed"));

        // a valid set: LE-level minimum wage above the floor, a location's region, tenant-wide flag
        String created = mvc.perform(post("/api/v1/saas/legal-parameters/override-sets").with(as(hr))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"lines":[
                                  {"key":"%s","legalEntityId":"%s","validFrom":"2026-01-01","value":5500000,
                                   "justification":"Thỏa ước lao động tập thể 2026"},
                                  {"key":"%s","legalEntityId":"%s","locationId":"%s","validFrom":"2025-01-01",
                                   "value":{"region":"II"},"justification":"Vùng theo thỏa thuận"},
                                  {"key":"%s","validFrom":"2025-01-01","value":true,"justification":"Company rule"}]}"""
                                .formatted(MIN_WAGE, le, REGION_MAP, le, loc, FLAG)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.overrideVersion").value(1))
                .andExpect(jsonPath("$.lines.length()").value(3))
                .andReturn().getResponse().getContentAsString();
        UUID setId = UUID.fromString(JsonPath.read(created, "$.id"));

        // a draft changes nothing
        assertThat(in(owner, () -> lps.value(MIN_WAGE, new Scope(le, null), march26)).orElseThrow().overridden())
                .isFalse();

        mvc.perform(post("/api/v1/saas/legal-parameters/override-sets/" + setId + "/submit").with(as(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.workflowInstanceId").isNotEmpty());
        mvc.perform(post("/api/v1/saas/legal-parameters/override-sets/" + setId + "/submit").with(as(hr)))
                .andExpect(status().isConflict());
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, setId);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/saas/legal-parameters/override-sets/" + setId).with(as(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.checkedAgainstPackId").value(v1.toString()));

        // the activation is announced through the SaaS outbox and every change is row-audited
        Map<String, Object> event = ADMIN.queryForMap("""
                select event_type, effective_date::text as eff, payload::text as payload from saas.outbox_event
                 where tenant_id = ? and aggregate_id = ?""", tenant, setId);
        assertThat(event.get("event_type")).isEqualTo("saas.LegalParameterOverridesActivated");
        assertThat(event.get("eff")).isEqualTo("2025-01-01");
        assertThat((String) event.get("payload")).contains(MIN_WAGE, REGION_MAP, FLAG, "\"overrideVersion\": 1");
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event
                 where tenant_id = ? and object_schema = 'saas' and object_type = 'legal_param_override'""",
                Integer.class, tenant)).isEqualTo(3);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event
                 where tenant_id = ? and object_type = 'legal_param_override_set' and object_id = ?
                   and jsonb_exists(change, 'status')""", Integer.class, tenant, setId)).isGreaterThanOrEqualTo(2);

        // resolution: the most specific matching override wins, other scopes keep the pack value
        var leWage = in(owner, () -> lps.value(MIN_WAGE, new Scope(le, null), march26)).orElseThrow();
        assertThat(leWage.asDecimal()).isEqualByComparingTo("5500000");
        assertThat(leWage.overridden()).isTrue();
        assertThat(leWage.packVersion()).isEqualTo(100);
        assertThat(in(owner, () -> lps.value(MIN_WAGE, Scope.tenant(), march26)).orElseThrow().asDecimal())
                .isEqualByComparingTo("5310000");
        assertThat(in(owner, () -> lps.value(MIN_WAGE, new Scope(le, null), june25)).orElseThrow().overridden())
                .isFalse();
        var region = in(owner, () -> lps.mapEntry(REGION_MAP, "79001", new Scope(le, loc), march26)).orElseThrow();
        assertThat(region.value()).isEqualTo(Map.of("region", "II"));
        assertThat(region.overridden()).isTrue();
        assertThat(in(owner, () -> lps.mapEntry(REGION_MAP, "79001", new Scope(le, null), march26)).orElseThrow()
                .value()).isEqualTo(Map.of("region", "I"));
        assertThat(in(owner, () -> lps.value(FLAG, new Scope(le, loc), march26)).orElseThrow().value()).isEqualTo(true);

        // the tenant's view: effective values with provenance and the version stamps
        mvc.perform(get("/api/v1/saas/legal-parameters/values").with(as(hr))
                        .param("asOf", "2026-03-01").param("legalEntityId", le.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packVersion").value(100))
                .andExpect(jsonPath("$.overrideVersion").value(1))
                .andExpect(jsonPath("$.values[?(@.key == '%s')].source".formatted(MIN_WAGE)).value("OVERRIDE"))
                .andExpect(jsonPath("$.values[?(@.key == '%s')].overrideLevel".formatted(MIN_WAGE))
                        .value("LEGAL_ENTITY"))
                .andExpect(jsonPath("$.values[?(@.key == '%s')].source".formatted(RATE)).value("PACK"))
                .andExpect(jsonPath("$.values[?(@.key == '%s')].mapRows".formatted(REGION_MAP)).value(2));
        mvc.perform(get("/api/v1/saas/legal-parameters/packs").with(as(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.version == 100)].current").value(true));

        // tenant isolation: the other tenant has no override set and sees the pack value
        assertThat(in(otherOwner, () -> lps.value(MIN_WAGE, new Scope(le, null), march26)).orElseThrow().overridden())
                .isFalse();
        mvc.perform(get("/api/v1/saas/legal-parameters/override-sets").with(as(otherHr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/v1/saas/legal-parameters/override-sets/" + setId).with(as(otherHr)))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/v1/saas/legal-parameters/values").with(as(otherOwner)))
                .andExpect(status().isForbidden());

        // a later pack raises the statutory floor above the override: the statute wins, the old pack stays readable
        UUID v2 = pack(101, "IT pack 101");
        value(v2, MIN_WAGE, "2025-01-01", "2026-01-01", "4960000", null, null);
        value(v2, MIN_WAGE, "2026-01-01", "2026-07-01", "5310000", null, null);
        value(v2, MIN_WAGE, "2026-07-01", null, "5600000", null, null);
        UUID map2 = value(v2, REGION_MAP, "2025-01-01", null, null, null, "{\"79001\":{\"region\":\"III\"}}");
        assertThat(map2).isNotNull();
        publish(v2);
        var aug = in(owner, () -> lps.value(MIN_WAGE, new Scope(le, null), LocalDate.of(2026, 8, 1))).orElseThrow();
        assertThat(aug.asDecimal()).isEqualByComparingTo("5600000");
        assertThat(aug.packVersion()).isEqualTo(101);
        assertThat(in(owner, () -> lps.mapEntry(REGION_MAP, "79001", Scope.tenant(), march26)).orElseThrow().value())
                .isEqualTo(Map.of("region", "III"));
        var old = in(owner, () -> lps.mapEntry(REGION_MAP, "79001", Scope.tenant(), march26, 100)).orElseThrow();
        assertThat(old.value()).isEqualTo(Map.of("region", "I"));
        assertThat(old.packVersion()).isEqualTo(100);
        // a published pack is immutable
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update(
                "update saas.legal_param_value set value_num = 1 where pack_id = ? and param_key = ?", v2, MIN_WAGE))
                .hasMessageContaining("cannot be modified");
    }

    // ---------------------------------------------------------------- fixtures (superuser, like the release job)

    static void definitions() {
        def(MIN_WAGE, "SCALAR", "MONEY", "FLOOR", "LOCATION");
        def(RATE, "SCALAR", "RATE", "NONE", null);
        def(REGION_MAP, "MAP", null, "ANY", "LOCATION");
        def(FLAG, "SCALAR", "BOOL", "ANY", "TENANT");
    }

    static void def(String key, String type, String scalar, String rule, String scope) {
        ADMIN.update("""
                insert into saas.legal_param_definition (param_key, domain_code, value_type, scalar_type, override_rule,
                       override_scope, description_vi, description_en)
                values (?, 'IT', ?, ?, ?, ?, ?, ?) on conflict (param_key) do nothing""",
                key, type, scalar, rule, scope, "IT " + key, "IT " + key);
    }

    static UUID pack(long version, String title) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into saas.legal_param_pack (id, pack_code, pack_version, title, legal_references)
                values (?, 'VN', ?, ?, '[{"doc":"IT"}]'::jsonb)""", id, version, title);
        return id;
    }

    static UUID value(UUID pack, String key, String from, String to, String num, String text, String json) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into saas.legal_param_value (id, pack_id, param_key, valid_from, valid_to, value_num, value_text,
                       value_json, legal_ref)
                values (?, ?, ?, cast(? as date), cast(? as date), cast(? as numeric), ?, cast(? as jsonb), 'IT')""",
                id, pack, key, from, to, num, text, json);
        return id;
    }

    static void publish(UUID pack) {
        ADMIN.update("update saas.legal_param_pack set status = 'SUPERSEDED' where pack_code = 'VN' and status = 'PUBLISHED'");
        ADMIN.update("""
                update saas.legal_param_pack set status = 'PUBLISHED', published_at = now(), content_sha256 = 'it'
                 where id = ?""", pack);
    }

    static <T> T in(TestUser user, Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(user.tenantId(), user.userId(), user.identityId().toString(),
                "lps-it", null), op);
    }
}
