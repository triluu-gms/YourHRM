package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_APPROVER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_AUTHOR;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_PUBLISHER;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * The operator back-office ({@code /api/v1/platform/**}, BR-SAAS-033): only operator-realm tokens with the right
 * platform role get in, and operator tokens never reach tenant APIs. Legal change P10 (draft → IN_TEST → APPROVED by
 * another operator → PUBLISHED, outbox event, FLOOR conflicts of tenants' ACTIVE overrides reported) and the
 * commercial side (subscription, entitlements, baseline protected, row audit under the operator).
 */
class PlatformBackOfficeIT extends IntegrationTest {

    final UUID author = Ids.newId();
    final UUID approver = Ids.newId();
    final UUID publisher = Ids.newId();
    final UUID sales = Ids.newId();

    @Test
    void onlyOperatorRealmTokensWithTheRightRoleGetIn() throws Exception {
        TestUser owner = FIX.owner(FIX.tenant("plat-sec"));
        mvc.perform(get("/api/v1/platform/legal-packs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/platform/legal-packs").with(as(owner)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not-an-operator"));
        mvc.perform(get("/api/v1/platform/legal-packs").with(asOperator(author)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/platform/commercial/plans").with(asOperator(author, LEGAL_AUTHOR)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/platform/legal-packs").with(asOperator(author, LEGAL_AUTHOR)))
                .andExpect(status().isOk());
        // an operator token is no tenant token
        mvc.perform(get("/api/v1/saas/me/capabilities").with(asOperator(author, LEGAL_AUTHOR)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("no-tenant"));
    }

    @Test
    void legalChangeFromDraftToPublicationReportsBrokenFloors() throws Exception {
        String sfx = Ids.newId().toString().substring(24).toUpperCase();
        String wage = "IT.PLAT_" + sfx + ".MIN_WAGE";
        String map = "IT.PLAT_" + sfx + ".REGION";
        define(wage, "SCALAR", "MONEY", "FLOOR", "LEGAL_ENTITY").andExpect(status().isCreated());
        define(map, "MAP", null, "NONE", null).andExpect(status().isCreated());
        define(map, "MAP", null, "NONE", null).andExpect(status().isConflict());

        UUID v1 = newPack("IT platform pack " + sfx, false);
        addValue(v1, wage, "2026-01-01", null, "\"abc\"", "Art. 3").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-value"));
        addValue(v1, wage, "2026-01-01", null, "5000000", null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("legal-ref-required"));
        addValue(v1, wage, "2026-01-01", null, "5000000", "Art. 3").andExpect(status().isOk());
        addValue(v1, wage, "2026-06-01", null, "5100000", "Art. 3").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("value-overlap"));
        mvc.perform(post("/api/v1/platform/legal-packs/" + v1 + "/values").with(asOperator(author, LEGAL_AUTHOR))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"key":"%s","validFrom":"2025-01-01","rows":{"79001":{"region":"I"},
                                 "01001":{"region":"I"}},"legalRef":"Annex"}""".formatted(map)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.values[?(@.key == '%s')].rows['79001'].region".formatted(map)).value("I"));

        step(v1, "submit-test", author, LEGAL_AUTHOR, "{}").andExpect(status().isUnprocessableContent());
        step(v1, "submit-test", author, LEGAL_AUTHOR, "{\"testSuiteRef\":\"golden-run-1\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_TEST"));
        addValue(v1, map, "2027-01-01", null, "{}", "x").andExpect(status().isConflict());
        step(v1, "approve", author, LEGAL_APPROVER, null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("four-eyes"));
        step(v1, "publish", publisher, LEGAL_PUBLISHER, null).andExpect(status().isConflict());
        step(v1, "approve", approver, LEGAL_APPROVER, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.approvedBy").value(approver.toString()));
        String published = step(v1, "publish", publisher, LEGAL_PUBLISHER, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.pack.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.pack.contentSha256").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(published, "$.changedKeys")).contains(wage, map);
        Map<String, Object> event = ADMIN.queryForMap("""
                select event_type, tenant_id = sys.global_tenant_id() as global from saas.outbox_event
                 where aggregate_id = ?""", v1);
        assertThat(event).containsEntry("event_type", "saas.LegalParameterPackPublished").containsEntry("global", true);

        // a tenant's ACTIVE FLOOR override at 5,100,000 for one legal entity
        UUID tenant = FIX.tenant("plat-lps");
        UUID le = FIX.legalEntity(tenant, "LE-" + sfx);
        UUID set = Ids.newId();
        ADMIN.update("""
                insert into saas.legal_param_override_set (tenant_id, id, override_version, status,
                       checked_against_pack_id, activated_at) values (?, ?, 1, 'ACTIVE', ?, now())""", tenant, set, v1);
        ADMIN.update("""
                insert into saas.legal_param_override (tenant_id, id, override_set_id, legal_entity_id, param_key,
                       valid_from, value_num, justification) values (?, ?, ?, ?, ?, date '2026-01-01', 5100000, 'CLA')""",
                tenant, Ids.newId(), set, le, wage);

        // the next pack raises the statutory wage above it from July: published, the conflict is reported
        UUID v2 = newPack("IT platform pack " + sfx + " (2)", true);
        String draft = mvc.perform(get("/api/v1/platform/legal-packs/" + v2).with(asOperator(author, LEGAL_AUTHOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supersedesPackId").value(v1.toString()))
                .andReturn().getResponse().getContentAsString();
        String copied = JsonPath.<List<String>>read(draft, "$.values[?(@.key == '%s')].id".formatted(wage)).getFirst();
        mvc.perform(delete("/api/v1/platform/legal-packs/" + v2 + "/values/" + copied)
                        .with(asOperator(author, LEGAL_AUTHOR)))
                .andExpect(status().isOk());
        addValue(v2, wage, "2026-01-01", "2026-07-01", "5000000", "Art. 3").andExpect(status().isOk());
        addValue(v2, wage, "2026-07-01", null, "5200000", "Decree X Art. 3").andExpect(status().isOk());
        step(v2, "submit-test", author, LEGAL_AUTHOR, "{\"testSuiteRef\":\"golden-run-2\"}").andExpect(status().isOk());
        step(v2, "approve", approver, LEGAL_APPROVER, null).andExpect(status().isOk());
        step(v2, "publish", publisher, LEGAL_PUBLISHER, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.changedKeys").value(Matchers.contains(wage)))
                .andExpect(jsonPath("$.effectiveDate").value("2026-07-01"))
                .andExpect(jsonPath("$.overrideConflicts.length()").value(1))
                .andExpect(jsonPath("$.overrideConflicts[0].tenantId").value(tenant.toString()))
                .andExpect(jsonPath("$.overrideConflicts[0].legalEntityId").value(le.toString()))
                .andExpect(jsonPath("$.overrideConflicts[0].violation.statutory").value(5200000));
        mvc.perform(get("/api/v1/platform/legal-packs/" + v1).with(asOperator(author, LEGAL_AUTHOR)))
                .andExpect(jsonPath("$.status").value("SUPERSEDED"));
        // published content never changes
        String v2Body = mvc.perform(get("/api/v1/platform/legal-packs/" + v2).with(asOperator(author, LEGAL_AUTHOR)))
                .andReturn().getResponse().getContentAsString();
        String anyValue = JsonPath.<List<String>>read(v2Body, "$.values[*].id").getFirst();
        mvc.perform(delete("/api/v1/platform/legal-packs/" + v2 + "/values/" + anyValue)
                        .with(asOperator(author, LEGAL_AUTHOR)))
                .andExpect(status().isConflict());
    }

    @Test
    void subscriptionsAndEntitlementsAreManagedAuditedAndAnnounced() throws Exception {
        String sfx = Ids.newId().toString().substring(24);
        UUID tenant = FIX.tenant("plat-com");
        TestUser owner = FIX.owner(tenant);
        UUID plan = Ids.newId();
        ADMIN.update("insert into saas.plan (id, code, name_vi, name_en) values (?, ?, 'Gói', 'Plan')", plan,
                "PLAT-" + sfx);
        UUID pv1 = planVersion(plan, 1, "{\"legal_entities\":2}");
        UUID pv2 = planVersion(plan, 2, "{\"legal_entities\":5}");
        ADMIN.update("""
                insert into saas.baseline_capability (feature_key, owner_module, description, valid_from)
                values ('baseline.it_platform', 'saas', 'IT', date '2020-01-01') on conflict do nothing""");

        mvc.perform(get("/api/v1/platform/commercial/plans").with(asOperator(sales, COMMERCIAL_ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '%s')].version".formatted(pv2)).value(2));
        commercial(tenant, "subscriptions", """
                {"planVersionId":"%s","startDate":"2026-02-01","committedSeats":50}""".formatted(pv1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscriptions.length()").value(1));
        commercial(tenant, "subscriptions", """
                {"planVersionId":"%s","startDate":"2026-04-01","billingCycle":"ANNUAL"}""".formatted(pv2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscriptions[0].planVersion").value(2))
                .andExpect(jsonPath("$.subscriptions[1].endDate").value("2026-03-31"));
        commercial(tenant, "entitlements", """
                {"featureKey":"baseline.it_platform","enabled":false,"validFrom":"2026-04-01"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("baseline-capability"));
        String granted = commercial(tenant, "entitlements", """
                {"featureKey":"limit.legal_entities","limitValue":7,"source":"ADDON","validFrom":"2026-04-01"}""")
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        commercial(tenant, "entitlements", """
                {"featureKey":"limit.legal_entities","limitValue":8,"validFrom":"2026-05-01"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("entitlement-overlap"));

        mvc.perform(get("/api/v1/saas/me/capabilities").with(as(owner)).param("asOf", "2026-05-01"))
                .andExpect(jsonPath("$.plan.version").value(2))
                .andExpect(jsonPath("$.limits['limit.legal_entities']").value(7));
        mvc.perform(get("/api/v1/saas/me/capabilities").with(as(owner)).param("asOf", "2026-03-01"))
                .andExpect(jsonPath("$.plan.version").value(1))
                .andExpect(jsonPath("$.limits['limit.legal_entities']").value(2));

        String entitlementId = JsonPath.<List<String>>read(granted, "$.entitlements[*].id").getFirst();
        commercial(tenant, "entitlements/" + entitlementId + "/end", "{\"validTo\":\"2026-06-01\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entitlements[0].validTo").value("2026-06-01"));
        mvc.perform(get("/api/v1/saas/me/capabilities").with(as(owner)).param("asOf", "2026-06-01"))
                .andExpect(jsonPath("$.limits['limit.legal_entities']").value(5));

        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.outbox_event where tenant_id = ? and event_type = 'saas.EntitlementsChanged'""",
                Integer.class, tenant)).isEqualTo(4);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event
                 where tenant_id = ? and object_schema = 'saas' and actor_type = 'OPERATOR' and operator_id = ?""",
                Integer.class, tenant, sales)).isGreaterThanOrEqualTo(5);
    }

    // ---------------------------------------------------------------- helpers

    ResultActions define(String key, String type, String scalar, String rule, String scope) throws Exception {
        return mvc.perform(post("/api/v1/platform/legal-packs/definitions").with(asOperator(author, LEGAL_AUTHOR))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"key":"%s","domainCode":"IT","valueType":"%s","scalarType":%s,"overrideRule":"%s",
                         "overrideScope":%s,"descriptionVi":"IT","descriptionEn":"IT"}"""
                        .formatted(key, type, json(scalar), rule, json(scope))));
    }

    UUID newPack(String title, boolean copy) throws Exception {
        String body = mvc.perform(post("/api/v1/platform/legal-packs").with(asOperator(author, LEGAL_AUTHOR))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"title":"%s","legalReferences":[{"doc":"IT/2026"}],"copyFromCurrent":%s}"""
                                .formatted(title, copy)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    ResultActions addValue(UUID pack, String key, String from, String to, String value, String ref)
            throws Exception {
        return mvc.perform(post("/api/v1/platform/legal-packs/" + pack + "/values")
                .with(asOperator(author, LEGAL_AUTHOR)).contentType(MediaType.APPLICATION_JSON).content("""
                        {"key":"%s","validFrom":"%s","validTo":%s,"value":%s,"legalRef":%s}"""
                        .formatted(key, from, json(to), value, json(ref))));
    }

    ResultActions step(UUID pack, String step, UUID operator, String role, String body) throws Exception {
        MockHttpServletRequestBuilder req = post("/api/v1/platform/legal-packs/" + pack + "/" + step)
                .with(asOperator(operator, role));
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req);
    }

    ResultActions commercial(UUID tenant, String path, String body) throws Exception {
        return mvc.perform(post("/api/v1/platform/commercial/tenants/" + tenant + "/" + path)
                .with(asOperator(sales, COMMERCIAL_ADMIN)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static UUID planVersion(UUID plan, int version, String limits) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into saas.plan_version (id, plan_id, plan_version, modules, limits, valid_from)
                values (?, ?, ?, '["core","hr"]', cast(? as jsonb), date '2025-01-01')""", id, plan, version, limits);
        return id;
    }

    static String json(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }
}
