package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.lifecycle.LifecycleJobs;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportService;
import vn.yourhrm.saas.internal.application.lifecycle.TenantPurgeService;
import vn.yourhrm.saas.internal.domain.lifecycle.ArchiveCipher;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.storage.ObjectStorage;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * P8 offboarding (BR-SAAS-018/019, NFR-SAAS-019): the Tenant Owner's full export (one tenant's rows of every module
 * schema, data dictionary, documents, encrypted archive, short-lived link, audit), the automatic export and retention
 * window at TERMINATING, legal holds, and the four-eyes purge with its certificate, which deletes the tenant's rows
 * only: the other tenant's data is untouched row for row, the audit log and the vendor records stay.
 */
class TenantDataLifecycleIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    TenantExportService exports;

    @Autowired
    TenantPurgeService purge;

    @Autowired
    LifecycleJobs jobs;

    @Autowired
    ObjectStorage storage;

    @Autowired
    JsonMapper json;

    final UUID ops1 = Ids.newId();
    final UUID ops2 = Ids.newId();

    record World(UUID tenant, TestUser owner, TestUser admin, UUID documentKeyTenant, String documentKey) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        OrgUnit u = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        PPL.employee(tenant, le, u, "Nguyễn Thị", "Ánh", LocalDate.of(2025, 1, 6));
        PPL.employee(tenant, le, u, "Trần Văn", "Đức", LocalDate.of(2025, 2, 3));
        UUID role = FIX.role(tenant, "OFFBOARD", false, SaasPermissions.OFFBOARDING_VIEW, SaasPermissions.TENANT_EXPORT,
                SaasPermissions.PRIVACY_VIEW, SaasPermissions.LEGAL_HOLD_UPDATE);
        TestUser owner = FIX.user(tenant, "owner-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(owner, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser admin = FIX.user(tenant, "admin-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        ADMIN.update("update saas.tenant set owner_identity_id = ? where id = ?", owner.identityId(), tenant);
        // a document version whose file is in object storage
        UUID doc = FIX.document(tenant, "Hợp đồng lao động");
        String key = tenant + "/core/2025/" + Ids.newId() + ".pdf";
        storage.put(tenant, key, "application/pdf", "%PDF-1.4 contract".getBytes(StandardCharsets.UTF_8), false);
        ADMIN.update("""
                insert into core.document_version (tenant_id, id, document_id, version_no, object_key, file_name,
                       content_type, size_bytes, sha256, scan_status)
                select ?, ?, ?, 1, ?, 'hd.pdf', 'application/pdf', 17, repeat('a', 64), 'CLEAN'
                """, tenant, Ids.newId(), doc, key);
        return new World(tenant, owner, admin, doc, key);
    }

    static org.springframework.test.web.servlet.request.RequestPostProcessor stepUp(TestUser user) {
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(j -> j.subject(user.identityId().toString()).claim("tenant_id", user.tenantId().toString())
                        .claim("acr", "2").claim("auth_time", java.time.Instant.now().getEpochSecond()));
    }

    ResultActions op(String method, String path, UUID operator, String body) throws Exception {
        var req = "GET".equals(method) ? get(path) : post(path);
        return mvc.perform(req.with(asOperator(operator, PLATFORM_OPS, COMMERCIAL_ADMIN))
                .contentType(MediaType.APPLICATION_JSON).content(body == null ? "{}" : body));
    }

    Map<String, Long> counts(UUID tenant) {
        Map<String, Long> m = new HashMap<>();
        ADMIN.queryForList("select table_name, row_count from saas.tenant_row_counts(?)", tenant)
                .forEach(r -> m.put((String) r.get("table_name"), ((Number) r.get("row_count")).longValue()));
        return m;
    }

    Map<String, byte[]> unzip(byte[] zip) throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                files.put(e.getName(), in.readAllBytes());
            }
        }
        return files;
    }

    @Test
    void theOwnerGetsTheWholeTenantInADocumentedEncryptedArchive() throws Exception {
        World w = world("exp-a");
        World other = world("exp-b");
        // only the owner may export the whole tenant
        mvc.perform(post("/api/v1/saas/offboarding/exports").with(as(w.admin())).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("owner-only"));
        String body = mvc.perform(post("/api/v1/saas/offboarding/exports").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Kết thúc hợp đồng\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.triggerType").value("OWNER_REQUEST"))
                .andReturn().getResponse().getContentAsString();
        UUID exportId = UUID.fromString(json.readTree(body).path("id").asString());
        // a second request returns the open one
        mvc.perform(post("/api/v1/saas/offboarding/exports").with(as(w.owner())).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(jsonPath("$.id").value(exportId.toString()));
        mvc.perform(get("/api/v1/saas/offboarding/exports/" + exportId + "/link").with(as(w.owner())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("export-not-ready"));

        assertThat(exports.drain()).isGreaterThanOrEqualTo(1);

        mvc.perform(get("/api/v1/saas/offboarding").with(as(w.owner()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.owner").value(true))
                .andExpect(jsonPath("$.exports[0].status").value("READY"))
                .andExpect(jsonPath("$.exports[0].formatVersion").value("yhrm-tenant-export/1"))
                .andExpect(jsonPath("$.exports[0].documentCount").value(1));
        mvc.perform(get("/api/v1/saas/offboarding/exports/" + exportId + "/link").with(as(w.admin())))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/saas/offboarding/exports/" + exportId + "/link").with(as(w.owner())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").isNotEmpty())
                .andExpect(jsonPath("$.decryptCommand").value(org.hamcrest.Matchers.containsString("-pbkdf2")));
        // D-dev2-03: the passphrase needs an MFA step-up, and is stored sealed only
        mvc.perform(get("/api/v1/saas/offboarding/exports/" + exportId + "/passphrase").with(as(w.owner())))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));
        String pass = json.readTree(mvc.perform(get("/api/v1/saas/offboarding/exports/" + exportId + "/passphrase")
                        .with(stepUp(w.owner()))).andExpect(status().isOk()).andReturn().getResponse()
                        .getContentAsString()).path("passphrase").asString();
        assertThat(pass).hasSizeGreaterThan(20);
        assertThat(ADMIN.queryForObject("""
                select count(*) from information_schema.columns
                 where table_schema = 'saas' and table_name = 'tenant_export' and column_name = 'passphrase'""",
                Integer.class)).isZero();
        byte[] sealed = ADMIN.queryForObject("select passphrase_enc from saas.tenant_export where id = ?",
                byte[].class, exportId);
        assertThat(sealed).isNotNull();
        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain(pass)
                .doesNotContain(pass.replace("-", ""));
        // no SQL over the row finds the clear value
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.tenant_export t
                 where t.id = ? and (position(convert_to(?, 'UTF8') in t.passphrase_enc) > 0
                                     or row_to_json(t)::text like '%' || ? || '%')""", Integer.class,
                exportId, pass, pass)).isZero();
        // an operator sees it only with a reason, logged for the tenant and in the platform chain
        op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/exports/" + exportId + "/passphrase", ops1, "{}")
                .andExpect(status().isUnprocessableContent());
        op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/exports/" + exportId + "/passphrase", ops1,
                "{\"reason\":\"Chủ tài khoản không còn đăng nhập được, ticket SUP-9\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.passphrase").value(pass));
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.operator_access_log
                 where tenant_id = ? and operator_id = ? and access_type = 'OFFBOARDING_HANDOVER' and action = 'UNMASK'
                   and object_type = 'tenant_export' and reason like 'Chủ tài khoản%'""", Integer.class,
                w.tenant(), ops1)).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.platform_audit_event
                 where tenant_id = ? and action = 'TENANT_EXPORT_PASSPHRASE_REVEALED'""", Integer.class,
                w.tenant())).isEqualTo(1);
        String objectKey = ADMIN.queryForObject("select object_key from saas.tenant_export where id = ?", String.class,
                exportId);
        Map<String, byte[]> files = unzip(ArchiveCipher.decrypt(storage.get(w.tenant(), objectKey), pass));

        JsonNode manifest = json.readTree(files.get("manifest.json"));
        assertThat(manifest.path("format").asString()).isEqualTo("yhrm-tenant-export/1");
        assertThat(manifest.path("tenantId").asString()).isEqualTo(w.tenant().toString());
        Map<String, Long> rows = new HashMap<>();
        manifest.path("tables").forEach(t -> rows.put(t.path("table").asString(), t.path("rows").asLong()));
        assertThat(rows.get("hr.person")).isEqualTo(2L);
        // the export row keeps the manifest's completeness (BR-SAAS-018, D-dev2-02)
        Map<String, Object> done = ADMIN.queryForMap("""
                select complete, cardinality(omitted_columns) as omitted, omitted_columns::text as names
                  from saas.tenant_export where id = ?""", exportId);
        assertThat(done.get("complete")).isEqualTo(manifest.path("complete").asBoolean());
        assertThat(((Number) done.get("omitted")).longValue())
                .isEqualTo(manifest.path("omittedColumnsCount").asLong());
        if (!manifest.path("complete").asBoolean()) {
            // hr.person is complete now (People decrypts, *_bidx excluded): whatever is left is named
            assertThat((String) done.get("names")).isNotEqualTo("{}").doesNotContain("hr.person.");
        }
        // SAAS-P2C-01/02: columns left out by design are kept apart with their reason and never omitted
        assertThat(manifest.path("excludedColumnsCount").asLong()).isPositive();
        assertThat(ADMIN.queryForObject("select jsonb_array_length(excluded_columns) from saas.tenant_export "
                + "where id = ?", Long.class, exportId)).isEqualTo(manifest.path("excludedColumnsCount").asLong());
        assertThat(ADMIN.queryForObject("""
                select excluded_columns @> '[{"column": "hr.person.national_id_bidx", "reason": "BLIND_INDEX"}]'
                  from saas.tenant_export where id = ?""", Boolean.class, exportId)).isTrue();
        assertThat((String) done.get("names")).doesNotContain("_bidx");
        assertThat(rows.get("core.legal_entity")).isEqualTo(1L);
        // D-dev2-08: the tenant gets a copy of its own audit log
        assertThat(rows.get("audit.audit_event")).isPositive();
        assertThat(rows).doesNotContainKeys("saas.tenant_key", "saas.subject_key", "saas.job",
                "saas.platform_audit_event", "hr.outbox_event");
        // every row of every table is the owner's tenant, never the other one
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            if (f.getKey().startsWith("data/")) {
                for (String line : new String(f.getValue(), StandardCharsets.UTF_8).split("\n")) {
                    if (!line.isBlank()) {
                        assertThat(json.readTree(line).path("tenant_id").asString()).as(f.getKey())
                                .isEqualTo(w.tenant().toString());
                    }
                }
            }
        }
        assertThat(new String(files.get("data/hr.person.jsonl"), StandardCharsets.UTF_8)).contains("Ánh")
                .doesNotContain(other.tenant().toString());
        // the data dictionary carries the classification; an encrypted column is either decrypted by its module's
        // TenantExportContributor (exported + decrypted, BR-SAAS-018) or listed and not exported
        JsonNode dict = json.readTree(files.get("data-dictionary.json"));
        JsonNode person = null;
        for (JsonNode t : dict.path("tables")) {
            if ("hr.person".equals(t.path("table").asString())) {
                person = t;
            }
        }
        assertThat(person).isNotNull();
        boolean sawEncrypted = false;
        for (JsonNode c : person.path("columns")) {
            if (c.path("name").asString().endsWith("_enc")) {
                sawEncrypted = true;
                assertThat(c.path("exported").asBoolean()).isEqualTo(c.path("decrypted").asBoolean());
            }
        }
        assertThat(sawEncrypted).isTrue();
        assertThat(new String(files.get("data/hr.person.jsonl"), StandardCharsets.UTF_8)).doesNotContain("_enc\"")
                .doesNotContain("_bidx\"");
        // the document file
        String docName = "documents/" + w.documentKey().substring(w.tenant().toString().length() + 1);
        assertThat(files.get(docName)).isEqualTo("%PDF-1.4 contract".getBytes(StandardCharsets.UTF_8));
        assertThat(files).containsKey("README.txt");
        // audited in the tenant's audit
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and object_id = ?""", Integer.class,
                w.tenant(), exportId)).isGreaterThanOrEqualTo(3);
        // operator overview
        op("GET", "/api/v1/platform/tenants/" + w.tenant() + "/exports", ops1, null).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(exportId.toString()));
        // the link window ends: EXPIRED, file deleted, sealed passphrase cleared
        ADMIN.update("update saas.tenant_export set expires_at = now() - interval '1 minute' where id = ?", exportId);
        assertThat(PlatformContext.call("test", exports::expire)).isGreaterThanOrEqualTo(1);
        Map<String, Object> expired = ADMIN.queryForMap(
                "select status, passphrase_enc is null as cleared from saas.tenant_export where id = ?", exportId);
        assertThat(expired.get("status")).isEqualTo("EXPIRED");
        assertThat(expired.get("cleared")).isEqualTo(true);
        mvc.perform(get("/api/v1/saas/offboarding/exports/" + exportId + "/passphrase").with(stepUp(w.owner())))
                .andExpect(status().isConflict());
    }

    @Test
    void terminationExportsAutomaticallyAndTheRetentionWindowLeadsToTerminated() throws Exception {
        World w = world("exp-term");
        op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/state", ops1,
                "{\"target\":\"TERMINATING\",\"reason\":\"Contract ended\"}").andExpect(status().isOk());
        Map<String, Object> t = ADMIN.queryForMap("""
                select purge_due_at > now() + interval '89 days' as due90,
                       (select trigger_type from saas.tenant_export e where e.tenant_id = t.id) as trig
                  from saas.tenant t where id = ?""", w.tenant());
        assertThat(t.get("due90")).isEqualTo(true);
        assertThat(t.get("trig")).isEqualTo("CONTRACT_END");
        // contract retention of 30 days
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/v1/platform/tenants/" + w.tenant() + "/retention")
                .with(asOperator(ops1, COMMERCIAL_ADMIN)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"retentionDays\":30}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.retentionDays").value(30));
        assertThat(ADMIN.queryForObject("select purge_due_at < now() + interval '31 days' from saas.tenant where id = ?",
                Boolean.class, w.tenant())).isTrue();
        // window over -> TERMINATED by the lifecycle pass
        ADMIN.update("update saas.tenant set purge_due_at = now() - interval '1 minute' where id = ?", w.tenant());
        // D-dev2-06: a TENANT legal hold keeps it in retention
        String hold = op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/legal-holds", ops1,
                "{\"scope\":\"TENANT\",\"reason\":\"Tranh chấp lao động\",\"reference\":\"TA-7\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        PlatformContext.call("test", jobs::runAll);
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, w.tenant()))
                .isEqualTo("TERMINATING");
        op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/legal-holds/" + json.readTree(hold).path("id")
                .asString() + "/release", ops1, "{\"reason\":\"Đã xong\"}").andExpect(status().isOk());
        PlatformContext.call("test", jobs::runAll);
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, w.tenant()))
                .isEqualTo("TERMINATED");
        assertThat(ADMIN.queryForObject("select count(*) from saas.tenant_state_transition where tenant_id = ? "
                + "and to_state = 'TERMINATED' and actor_type = 'SYSTEM'", Integer.class, w.tenant())).isEqualTo(1);
    }

    @Test
    void thePurgeNeedsTwoOperatorsTheWindowAndNoHoldAndDeletesOnlyThatTenant() throws Exception {
        World w = world("purge-a");
        World other = world("purge-b");
        op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/state", ops1,
                "{\"target\":\"TERMINATING\",\"reason\":\"Contract ended\"}").andExpect(status().isOk());
        // not yet: in retention
        op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/purge-runs", ops1, "{\"reason\":\"T-1\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("tenant-not-terminated"));
        exports.drain(); // the automatic CONTRACT_END export is built: a sealed passphrase exists
        assertThat(ADMIN.queryForObject("select count(*) from saas.tenant_export where tenant_id = ? "
                + "and passphrase_enc is not null", Integer.class, w.tenant())).isEqualTo(1);
        op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/state", ops1,
                "{\"target\":\"TERMINATED\",\"reason\":\"Retention over\"}").andExpect(status().isOk());
        op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/purge-runs", ops1, "{\"reason\":\"T-1\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("retention-not-ended"));
        ADMIN.update("update saas.tenant set purge_due_at = now() - interval '1 day' where id = ?", w.tenant());

        // a TENANT legal hold stops it
        String hold = op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/legal-holds", ops1,
                "{\"scope\":\"TENANT\",\"reason\":\"Thanh tra\",\"reference\":\"CV-12\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/purge-runs", ops1, "{\"reason\":\"T-1\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("legal-hold"));
        op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/legal-holds/" + json.readTree(hold).path("id")
                .asString() + "/release", ops1, "{\"reason\":\"Đã xong thanh tra\"}").andExpect(status().isOk());

        // D-dev2-08: a live customer tenant (activated once) waits for the legal decision on its audit log
        ADMIN.update("update saas.tenant set activated_at = now() - interval '2 years' where id = ?", w.tenant());
        op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/purge-runs", ops1, "{\"reason\":\"T-1\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("purge-blocked-pending-legal"));
        // from here on the tenant is a trial that never went live
        ADMIN.update("update saas.tenant set activated_at = null where id = ?", w.tenant());
        // D-dev2-07: operator access stays a vendor record after the purge
        ADMIN.update("""
                insert into saas.operator_access_log (tenant_id, operator_id, operator_display, access_type, reason,
                       action, object_type)
                values (?, ?, 'Ops One', 'OFFBOARDING_HANDOVER', 'Bàn giao bản xuất', 'EXPORT', 'tenant_export')""",
                w.tenant(), ops1);

        Map<String, Long> otherBefore = counts(other.tenant());
        long auditBefore = ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ?",
                Long.class, w.tenant());
        op("GET", "/api/v1/platform/tenants/" + w.tenant() + "/data-footprint", ops1, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.purgeWindowOpen").value(false));

        String run = op("POST", "/api/v1/platform/tenants/" + w.tenant() + "/purge-runs", ops1, "{\"reason\":\"T-1\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PLANNED"))
                .andReturn().getResponse().getContentAsString();
        String runId = json.readTree(run).path("id").asString();
        assertThat(json.readTree(run).path("plan").asString()).contains("hr.person");
        String approve = "/api/v1/platform/tenants/" + w.tenant() + "/purge-runs/" + runId + "/approve";
        String ticket = "{\"ticket\":\"CHG-2026-118\"}";
        op("POST", approve, ops1, ticket).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("four-eyes"));
        op("POST", approve, ops2, null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("ticket-required"));
        op("POST", approve, ops2, ticket).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("purge-window-closed"));
        // the purge function itself refuses outside the window, even for the platform role
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.queryForObject(
                "select saas.purge_tenant_rows(?, 'hr.person', 10)", Long.class,
                w.tenant())).rootCause().hasMessageContaining("purge window closed");

        ADMIN.execute("GRANT yhrm_purger TO yhrm_owner");
        try {
            op("POST", approve, ops2, ticket).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("RUNNING"))
                    .andExpect(jsonPath("$.windowTicket").value("CHG-2026-118"));
            // the window does not let the platform purge a tenant that is not TERMINATED
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.queryForObject(
                    "select saas.purge_tenant_rows(?, 'hr.person', 10)", Long.class, other.tenant()))
                    .rootCause().hasMessageContaining("only a TERMINATED tenant is purged");
            PlatformContext.call("test", purge::drain);
        } finally {
            ADMIN.execute("REVOKE yhrm_purger FROM yhrm_owner");
        }
        op("GET", "/api/v1/platform/tenants/" + w.tenant() + "/purge-runs/" + runId, ops1, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.certificateSha256").isNotEmpty());

        // the tenant's purgeable rows are gone; vendor records and the audit log stay
        Map<String, Long> after = counts(w.tenant());
        assertThat(after.get("hr.person")).isZero();
        assertThat(after.get("hr.employment")).isZero();
        assertThat(after.get("core.legal_entity")).isZero();
        assertThat(after.get("core.document_version")).isZero();
        assertThat(after.get("saas.tenant_state_transition")).isPositive();
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ?", Long.class,
                w.tenant())).isGreaterThanOrEqualTo(auditBefore);
        assertThat(storage.get(other.tenant(), other.documentKey())).isNotEmpty();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> storage.get(w.tenant(), w.documentKey()))
                .isInstanceOf(IllegalStateException.class);
        Map<String, Object> t = ADMIN.queryForMap("select state, purged_at from saas.tenant where id = ?", w.tenant());
        assertThat(t.get("state")).isEqualTo("PURGED");
        assertThat(ADMIN.queryForObject("select count(*) from saas.tenant_export where tenant_id = ? "
                + "and passphrase_enc is not null", Integer.class, w.tenant())).isZero();
        assertThat(t.get("purged_at")).isNotNull();
        // the other tenant: every table, row for row
        assertThat(counts(other.tenant())).isEqualTo(otherBefore);
        // the certificate in the platform audit chain
        String cert = ADMIN.queryForObject("""
                select detail::text from saas.platform_audit_event
                 where tenant_id = ? and action = 'TENANT_PURGE_CERTIFICATE'""", String.class, w.tenant());
        JsonNode c = json.readTree(cert);
        assertThat(c.path("deletedRows").path("hr.person").asLong()).isEqualTo(2);
        assertThat(c.path("approvedBy").asString()).isEqualTo(ops2.toString());
        assertThat(c.path("retainedVendorRecords").has("saas.tenant_state_transition")).isTrue();
        assertThat(c.path("retainedVendorRecords").path("saas.operator_access_log").asLong()).isEqualTo(1);
        assertThat(c.path("windowTicket").asString()).isEqualTo("CHG-2026-118");
        assertThat(c.path("otherStores").path("object-storage").asInt()).isPositive();
        assertThat(c.path("otherStores").path("local-cache").asInt()).isEqualTo(4);
        assertThat(c.path("otherStores").path("search").asString()).contains("PostgreSQL");
        assertThat(c.path("notCovered").toString()).contains("valkey: not deployed")
                .contains("reporting-store: not deployed").doesNotContain("object-storage");
        // D-dev2-11: platform audit at start and end, with the window ticket
        assertThat(ADMIN.queryForList("""
                select action from saas.platform_audit_event
                 where tenant_id = ? and action in ('TENANT_PURGE_STARTED', 'TENANT_PURGE_FINISHED')
                   and detail->>'ticket' = 'CHG-2026-118' order by occurred_at""", String.class, w.tenant()))
                .containsExactly("TENANT_PURGE_STARTED", "TENANT_PURGE_FINISHED");
    }

    @Test
    void theDpoPlacesCategoryHoldsButNotTenantHolds() throws Exception {
        World w = world("hold-dpo");
        mvc.perform(post("/api/v1/saas/privacy/legal-holds").with(as(w.admin())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"scope\":\"TENANT\",\"reason\":\"x\"}")).andExpect(status().isUnprocessableContent());
        String h = mvc.perform(post("/api/v1/saas/privacy/legal-holds").with(as(w.admin()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scope\":\"CATEGORY\",\"dataCategory\":\"HR_LABOUR_RECORD\",\"reason\":\"Tranh chấp\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        mvc.perform(get("/api/v1/saas/privacy/legal-holds?activeOnly=true").with(as(w.admin())))
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(post("/api/v1/saas/privacy/legal-holds/" + json.readTree(h).path("id").asString() + "/release")
                .with(as(w.admin())).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Đã giải quyết\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.releasedAt").isNotEmpty());
    }
}
