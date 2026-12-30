package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.lifecycle.SandboxService;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Tenant sandbox (BR-SAAS-031): the Tenant Admin requests one; the worker creates a separate, never-activated tenant
 * without a subscription and copies the module data with the personal data masked, no ciphertext and the tables that
 * hold ciphertext skipped; the source is untouched; the copy refuses a target that is not a sandbox of the source; at
 * its end the sandbox is terminated with no retention and without the offboarding export.
 */
class TenantSandboxIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    SandboxService sandboxes;

    @Autowired
    JsonMapper json;

    @Autowired
    vn.yourhrm.saas.internal.application.billing.BillingExclusions exclusions;

    @Autowired
    vn.yourhrm.saas.internal.infra.identity.InMemoryIdentityProvisioning idp;

    record World(UUID tenant, TestUser admin) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        OrgUnit u = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        PPL.employee(tenant, le, u, "Nguyễn Thị", "Ánh", LocalDate.of(2025, 1, 6));
        PPL.employee(tenant, le, u, "Trần Văn", "Đức", LocalDate.of(2025, 2, 3));
        UUID role = FIX.role(tenant, "SBX", false, SaasPermissions.SANDBOX_CREATE);
        TestUser admin = FIX.user(tenant, "sbx-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        ADMIN.update("update saas.tenant set owner_identity_id = ? where id = ?", admin.identityId(), tenant);
        return new World(tenant, admin);
    }

    long count(String table, UUID tenant) {
        return ADMIN.queryForObject("select count(*) from " + table + " where tenant_id = ?", Long.class, tenant);
    }

    @Test
    void aMaskedCopyOfTheModuleDataInASeparateUnbilledTenantThatEnds() throws Exception {
        World w = world("sbx-a");
        World other = world("sbx-b");
        long otherPersons = count("hr.person", other.tenant());
        // every name column of hr.person filled in the source (only full_name has a pii comment today)
        ADMIN.update("update hr.person set middle_name = 'Thị', latin_name = 'Nguyen Thi Anh', preferred_name = 'Ánh'"
                + " where tenant_id = ?", w.tenant());
        // the source's capabilities: a module and the plan's sandbox lifetime (D-dev2-20 / 21)
        ADMIN.update("insert into saas.entitlement (tenant_id, feature_key, is_enabled, limit_value, source, valid_from)"
                + " values (?, 'module.pay', true, null, 'OVERRIDE', current_date - 10),"
                + " (?, 'limit.sandbox.days', true, 45, 'OVERRIDE', current_date - 10)", w.tenant(), w.tenant());
        List<String> sourceNames = ADMIN.queryForList(
                "select family_name || ' ' || given_name from hr.person where tenant_id = ? order by id", String.class,
                w.tenant());

        // a reason is required; the request is masked by default
        mvc.perform(post("/api/v1/saas/sandboxes").with(as(w.admin())).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason-required"));
        String body = mvc.perform(post("/api/v1/saas/sandboxes").with(as(w.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Thử cấu hình lương\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.maskPii").value(true))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(json.readTree(body).path("id").asString());
        // one open sandbox per tenant
        mvc.perform(post("/api/v1/saas/sandboxes").with(as(w.admin())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"again\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("sandbox-open"));

        assertThat(sandboxes.run()).isGreaterThanOrEqualTo(1);

        Map<String, Object> row = ADMIN.queryForMap(
                "select status, sandbox_tenant_id, copied::text as copied, skipped::text as skipped, expires_at, error"
                        + " from saas.tenant_sandbox where tenant_id = ? and id = ?", w.tenant(), id);
        assertThat(row.get("status")).as(String.valueOf(row.get("error"))).isEqualTo("READY");
        UUID sbx = (UUID) row.get("sandbox_tenant_id");
        assertThat(row.get("expires_at")).isNotNull();

        // a separate tenant: a sandbox of the source, ACTIVE but never activated, no subscription (not billed)
        Map<String, Object> t = ADMIN.queryForMap("select slug, state, is_sandbox, source_tenant_id, activated_at,"
                + " owner_identity_id, identity_realm from saas.tenant where id = ?", sbx);
        assertThat(t.get("is_sandbox")).isEqualTo(true);
        assertThat(t.get("source_tenant_id")).isEqualTo(w.tenant());
        assertThat(t.get("state")).isEqualTo("ACTIVE");
        assertThat(t.get("activated_at")).isNull();
        assertThat(t.get("identity_realm")).isNull();
        assertThat(t.get("owner_identity_id")).isEqualTo(w.admin().identityId());
        assertThat((String) t.get("slug")).contains("-sbx-");
        // D-dev2-21: lifetime from the plan limit sandbox.days (45), not the configured 30
        assertThat(ADMIN.queryForObject("select expires_at between now() + interval '44 days' and now() + interval"
                + " '46 days' from saas.tenant_sandbox where tenant_id = ? and id = ?", Boolean.class, w.tenant(), id))
                .isTrue();
        // D-dev2-20: no subscription; the source's capabilities as OVERRIDE entitlements ending with the sandbox
        List<Map<String, Object>> ents = ADMIN.queryForList("select feature_key, source, limit_value,"
                + " valid_to = ((select expires_at from saas.tenant_sandbox where tenant_id = ? and id = ?)"
                + " at time zone 'Asia/Ho_Chi_Minh')::date + 1 as ends_with_sandbox"
                + " from saas.entitlement where tenant_id = ? order by feature_key", w.tenant(), id, sbx);
        assertThat(ents).extracting(e -> e.get("feature_key")).containsExactly("limit.sandbox.days", "module.pay");
        assertThat(ents).allSatisfy(e -> {
            assertThat(e.get("source")).isEqualTo("OVERRIDE");
            assertThat(e.get("ends_with_sandbox")).isEqualTo(true);
        });
        assertThat(ADMIN.queryForObject("select count(*) from saas.subscription where tenant_id = ?", Long.class, sbx))
                .isZero();
        // D-dev2-19: the source's owner (and nobody else) signs in to the sandbox with the same account
        String sbxOrg = idp.organizationOf(sbx).orElseThrow();
        assertThat(idp.isMember(sbxOrg, w.admin().identityId())).isTrue();
        assertThat(idp.isMember(sbxOrg, other.admin().identityId())).isFalse();
        assertThat(ADMIN.queryForObject("select detail ->> 'outcome' from saas.platform_audit_event where tenant_id = ?"
                + " and action = 'TENANT_SANDBOX_SIGN_IN'", String.class, w.tenant())).isEqualTo("OPENED");
        // D-dev2-20: the real exclusion bean (SandboxBillingExclusions): a sandbox is never metered nor invoiced
        assertThat(exclusions.excluded(sbx)).isTrue();
        assertThat(exclusions.excluded(w.tenant())).isFalse();
        UUID billingOps = Ids.newId();
        mvc.perform(post("/api/v1/platform/billing/usage/metering-runs")
                        .with(asOperator(billingOps, PLATFORM_OPS)).contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select count(*) from saas.usage_record where tenant_id = ?", Long.class, sbx))
                .isZero();
        mvc.perform(post("/api/v1/platform/billing/tenants/{t}/invoices", sbx)
                        .with(asOperator(billingOps, COMMERCIAL_ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("billing-excluded"));

        // the module data is copied with the same ids, personal data masked, no ciphertext
        assertThat(count("hr.person", sbx)).isEqualTo(count("hr.person", w.tenant())).isEqualTo(2);
        assertThat(count("hr.employment", sbx)).isEqualTo(count("hr.employment", w.tenant()));
        assertThat(count("core.org_unit", sbx)).isEqualTo(count("core.org_unit", w.tenant()));
        assertThat(ADMIN.queryForList("select id from hr.person where tenant_id = ? order by id", UUID.class, sbx))
                .isEqualTo(ADMIN.queryForList("select id from hr.person where tenant_id = ? order by id", UUID.class,
                        w.tenant()));
        List<Map<String, Object>> masked = ADMIN.queryForList(
                "select family_name, middle_name, given_name, full_name, latin_name, preferred_name, birth_date,"
                        + " national_id_enc from hr.person where tenant_id = ?", sbx);
        assertThat(masked).allSatisfy(p -> {
            // D-dev2-18: every name column is masked, with or without a pii comment
            for (String c : List.of("family_name", "middle_name", "given_name", "full_name", "latin_name",
                    "preferred_name")) {
                assertThat((String) p.get(c)).as(c).startsWith("SBX-");
            }
            assertThat(p.get("birth_date")).isNull();
            assertThat(p.get("national_id_enc")).isNull();
        });
        assertThat(ADMIN.queryForObject("select count(*) from hr.person where tenant_id = ? and (family_name like"
                + " '%Nguyễn%' or family_name like '%Trần%' or given_name in ('Ánh', 'Đức'))", Long.class, sbx)).isZero();
        // the tables that hold ciphertext are skipped, and the report says why
        JsonNode copied = json.readTree((String) row.get("copied"));
        JsonNode skipped = json.readTree((String) row.get("skipped"));
        assertThat(copied.path("hr.person").asLong()).isEqualTo(2);
        assertThat(skipped.path("hr.bank_account").asString()).contains("ciphertext");
        assertThat(skipped.path("hr.person_identity_doc").asString()).contains("ciphertext");
        // D-dev2-18: the report lists the personal data kept as it is (copied tables only), for the DPO
        JsonNode unmasked = json.readTree(ADMIN.queryForObject(
                "select unmasked::text from saas.tenant_sandbox where tenant_id = ? and id = ?", String.class,
                w.tenant(), id));
        List<String> expected = ADMIN.queryForList("select table_name || '.' || column_name from"
                + " saas.sandbox_unmasked_columns() order by 1", String.class).stream()
                .filter(c -> copied.has(c.substring(0, c.lastIndexOf('.')))).toList();
        assertThat(unmasked.propertyNames()).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(ADMIN.queryForList("select table_name || '.' || column_name || ' ' || why from"
                + " saas.sandbox_unmasked_columns()", String.class))
                .contains("hr.tax_residency.status constrained by a CHECK or a foreign key")
                .noneMatch(c -> c.startsWith("hr.person.family_name") || c.startsWith("hr.person.given_name"));
        // nothing outside the module schemas
        assertThat(copied.propertyNames()).allMatch(n -> n.matches("^(core|hr|att|pay|rec)\\..*"));
        // the source's audit log is not copied: the sandbox's own audit log has only the copy's inserts, and they
        // carry no clear personal data
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event a where a.tenant_id = ? and exists"
                + " (select 1 from audit.audit_event s where s.tenant_id = ? and s.id = a.id)", Long.class, sbx,
                w.tenant())).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and action <> 'INSERT'",
                Long.class, sbx)).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and (change::text"
                + " like '%Nguyễn%' or change::text like '%Ánh%')", Long.class, sbx)).isZero();

        // the source and the other tenant are untouched
        assertThat(ADMIN.queryForList("select family_name || ' ' || given_name from hr.person where tenant_id = ?"
                + " order by id", String.class, w.tenant())).isEqualTo(sourceNames);
        assertThat(count("hr.person", other.tenant())).isEqualTo(otherPersons);
        assertThat(ADMIN.queryForObject("select count(*) from saas.platform_audit_event where tenant_id = ?"
                + " and action = 'TENANT_SANDBOX_CREATED'", Long.class, w.tenant())).isEqualTo(1);

        // the copy refuses a target that is not a sandbox of the source
        assertThatThrownBy(() -> ADMIN.queryForObject("select saas.copy_tenant_rows(?, ?, 'hr.person', true)",
                Long.class, w.tenant(), other.tenant())).rootCause().hasMessageContaining("is not a sandbox of");
        assertThatThrownBy(() -> ADMIN.queryForObject("select saas.copy_tenant_rows(?, ?, 'hr.person', true)",
                Long.class, other.tenant(), sbx)).rootCause().hasMessageContaining("is not a sandbox of");
        assertThatThrownBy(() -> ADMIN.queryForObject("select saas.copy_tenant_rows(?, ?, 'hr.bank_account', true)",
                Long.class, w.tenant(), sbx)).rootCause().hasMessageContaining("is not copied");
        // the platform role may run it, the tenant role may not
        assertThat(ADMIN.queryForObject("select has_function_privilege('yhrm_app_saas',"
                + " 'saas.copy_tenant_rows(uuid, uuid, text, boolean)', 'execute')", Boolean.class)).isFalse();

        // the tenant sees its sandbox, not the other tenant's
        mvc.perform(get("/api/v1/saas/sandboxes").with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].status").value("READY"));
        mvc.perform(get("/api/v1/saas/sandboxes").with(as(other.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        // the operator sees it with its copy report
        UUID ops = Ids.newId();
        mvc.perform(get("/api/v1/platform/sandboxes").param("tenantId", w.tenant().toString())
                        .with(asOperator(ops, PLATFORM_OPS, COMMERCIAL_ADMIN)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].sandboxSlug").value(t.get("slug")));

        // D-dev2-21: the requester is reminded 7 days and 1 day before the end, once each
        String reminders = "select count(*) from core.notification where tenant_id = ? and recipient_user_id = ?"
                + " and event_code = 'saas.TenantSandboxExpiring'";
        ADMIN.update("update saas.tenant_sandbox set expires_at = now() + interval '6 days' where tenant_id = ? and id = ?",
                w.tenant(), id);
        sandboxes.run();
        sandboxes.run();
        assertThat(ADMIN.queryForObject(reminders, Long.class, w.tenant(), w.admin().userId())).isEqualTo(1);
        ADMIN.update("update saas.tenant_sandbox set expires_at = now() + interval '20 hours' where tenant_id = ? and id = ?",
                w.tenant(), id);
        sandboxes.run();
        sandboxes.run();
        assertThat(ADMIN.queryForObject(reminders, Long.class, w.tenant(), w.admin().userId())).isEqualTo(2);

        // the operator ends it (reason required): EXPIRED, the sandbox tenant TERMINATING with no retention and no export
        String end = "/api/v1/platform/sandboxes/" + w.tenant() + "/" + id + "/end";
        mvc.perform(post(end).with(asOperator(ops, PLATFORM_OPS)).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isUnprocessableContent());
        mvc.perform(post(end).with(asOperator(ops, PLATFORM_OPS)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Đào tạo xong\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXPIRED"));
        Map<String, Object> ended = ADMIN.queryForMap(
                "select state, retention_days, purge_due_at <= now() as due from saas.tenant where id = ?", sbx);
        assertThat(ended.get("state")).isEqualTo("TERMINATING");
        assertThat(ended.get("retention_days")).isEqualTo(0);
        assertThat(ended.get("due")).isEqualTo(true);
        assertThat(count("saas.tenant_export", sbx)).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from saas.entitlement where tenant_id = ?"
                // the sandbox's day is the VN date (00:00-07:00 VN the database's UTC current_date is a day behind)
                + " and (valid_to is null or valid_to > (now() at time zone 'Asia/Ho_Chi_Minh')::date + 1)",
                Long.class, sbx)).isZero();
        // the source can request a new one now
        // without masking: only the Tenant Owner or a Tenant Admin, with a reason, audited
        UUID role = ADMIN.queryForObject("select role_id from core.role_assignment where tenant_id = ? and user_id = ?",
                UUID.class, w.tenant(), w.admin().userId());
        TestUser plainAdmin = FIX.user(w.tenant(), "sbx2-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(plainAdmin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        mvc.perform(post("/api/v1/saas/sandboxes").with(as(plainAdmin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Đối chiếu\",\"maskPii\":false}")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("unmask-owner-or-admin"));
        String unmaskedBody = mvc.perform(post("/api/v1/saas/sandboxes").with(as(w.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Lần hai\",\"maskPii\":false}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.maskPii").value(false))
                .andReturn().getResponse().getContentAsString();
        UUID second = UUID.fromString(json.readTree(unmaskedBody).path("id").asString());
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ?"
                + " and action = 'SANDBOX_UNMASKED_REQUESTED' and object_id = ?", Long.class, w.tenant(), second))
                .isEqualTo(1);
    }

    @Test
    void theTenantPermissionIsRequired() throws Exception {
        UUID tenant = FIX.tenant("sbx-c");
        TestUser plain = FIX.user(tenant, "plain-" + tenant.toString().substring(24) + "@test.local");
        mvc.perform(post("/api/v1/saas/sandboxes").with(as(plain)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"x\"}")).andExpect(status().isForbidden());
    }
}
