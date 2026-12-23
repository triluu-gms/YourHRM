package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.core.api.DocumentRetention;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;
import vn.yourhrm.support.TestObjectStorage;

/** BR-CORE-104: due dates by retention class and anchor, purge of due documents, legal hold, archive. */
class DocumentRetentionIT extends IntegrationTest {

    @Autowired
    DocumentRetention documentRetention;

    @Autowired
    vn.yourhrm.core.internal.application.DocumentRetentionService retentionService;

    private static <T> T as(TestUser user, java.util.concurrent.Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(user.tenantId(), user.userId(), user.identityId().toString(),
                "t", "vi-VN"), call);
    }

    private UUID doc(UUID tenant, String retentionClass, UUID person, String createdAt) {
        UUID id = UUID.randomUUID();
        String key = tenant + "/core/2010/" + id;
        ADMIN.update("""
                insert into core.document (tenant_id, id, owner_module, owner_entity_type, subject_person_id,
                       document_type_code, title, retention_class, status, current_version_no, created_at)
                values (?, ?, 'core', 'core.legal_entity', ?, 'EVIDENCE', ?, ?, 'ACTIVE', 1, cast(? as timestamptz))""",
                tenant, id, person, "Doc " + retentionClass, retentionClass, createdAt);
        ADMIN.update("""
                insert into core.document_version (tenant_id, document_id, version_no, object_key, file_name, content_type,
                       size_bytes, sha256, scan_status) values (?, ?, 1, ?, 'a.pdf', 'application/pdf', 1, repeat('a', 64), 'CLEAN')""",
                tenant, id, key);
        new TestObjectStorage().put(tenant, key, "application/pdf", new byte[] {1}, false);
        return id;
    }

    private String key(UUID tenant, UUID doc) {
        return tenant + "/core/2010/" + doc;
    }

    private String docStatus(UUID tenant, UUID doc) {
        return ADMIN.queryForObject("select status from core.document where tenant_id = ? and id = ?", String.class,
                tenant, doc);
    }

    private static void tenantRetention(UUID tenant, String category, String period) {
        ADMIN.update("""
                insert into saas.retention_policy (tenant_id, data_category, retention_period, anchor_event, action)
                values (?, ?, cast(? as interval), 'RECORD_DATE', 'PURGE')""", tenant, category, period);
    }

    private static LocalDate dueDate(UUID doc) {
        return ADMIN.queryForObject("""
                select (retention_due_at at time zone 'Asia/Ho_Chi_Minh')::date from core.document where id = ?""",
                LocalDate.class, doc);
    }

    /**
     * CORE-P2-26: the tenant's period in the SaaS retention register lengthens retention beyond the legal floor; a
     * shorter one is ignored; ARCHIVED after the tenant setting's months.
     */
    @Test
    void tenantOverridesOnlyLengthenRetentionAndArchivingIsATenantSetting() throws Exception {
        UUID tenant = FIX.tenant("doc-ret-ovr");
        TestUser owner = FIX.owner(tenant);
        TestLegalParameters.define(tenant, "RETENTION.COMPANY_RECORDS_YEARS", 10);
        TestLegalParameters.define(tenant, "RETENTION.CONTRACT_RECORDS_YEARS", 10);
        TestLegalParameters.define(tenant, "RETENTION.MISC_RECORDS_YEARS", 2);
        tenantRetention(tenant, "COMPANY_RECORDS", "12 years 6 months");  // longer: applies
        tenantRetention(tenant, "CONTRACT_RECORDS", "5 years");           // shorter than the floor: ignored
        tenantRetention(tenant, "UNSET_RECORDS", "30 years");             // no legal floor: kept anyway
        // another tenant's longer override does not leak
        UUID other = FIX.tenant("doc-ret-ovr-other");
        tenantRetention(other, "MISC_RECORDS", "50 years");

        UUID longer = doc(tenant, "COMPANY_RECORDS", null, "2010-03-01T00:00:00Z");   // floor 2020, override 2022-09
        UUID shorter = doc(tenant, "CONTRACT_RECORDS", null, "2010-03-01T00:00:00Z"); // floor 2020 (5 y ignored)
        UUID unset = doc(tenant, "UNSET_RECORDS", null, "1990-03-01T00:00:00Z");      // kept
        UUID recent = doc(tenant, "MISC_RECORDS", null, "2025-01-15T00:00:00Z");      // 2 y floor → 2027, not archived

        mvc.perform(post("/api/v1/core/document-retention/run").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.purged").value(2)).andExpect(jsonPath("$.archived").value(0));
        assertThat(dueDate(longer)).isEqualTo(LocalDate.of(2022, 9, 1));
        assertThat(dueDate(shorter)).isEqualTo(LocalDate.of(2020, 3, 1));
        assertThat(dueDate(recent)).isEqualTo(LocalDate.of(2027, 1, 15));
        assertThat(ADMIN.queryForObject("select retention_due_at is null from core.document where id = ?",
                Boolean.class, unset)).isTrue();
        assertThat(docStatus(tenant, longer)).isEqualTo("PURGED");   // 2022 is past as well
        assertThat(docStatus(tenant, shorter)).isEqualTo("PURGED");
        assertThat(docStatus(tenant, unset)).isEqualTo("ACTIVE");

        UUID kept = doc(tenant, "COMPANY_RECORDS", null, "2015-03-01T00:00:00Z");     // floor 2025 (past), override 2027-09
        UUID contract = doc(tenant, "CONTRACT_RECORDS", null, "2024-03-01T00:00:00Z"); // floor 2034 (5 y ignored)
        mvc.perform(post("/api/v1/core/document-retention/run").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.purged").value(0));
        assertThat(dueDate(kept)).isEqualTo(LocalDate.of(2027, 9, 1));
        assertThat(docStatus(tenant, kept)).isEqualTo("ACTIVE");
        assertThat(dueDate(contract)).isEqualTo(LocalDate.of(2034, 3, 1));

        mvc.perform(get("/api/v1/core/document-retention/policies").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.retentionClass == 'COMPANY_RECORDS')].source").value("TENANT_OVERRIDE"))
                .andExpect(jsonPath("$[?(@.retentionClass == 'COMPANY_RECORDS')].retentionMonths").value(150))
                .andExpect(jsonPath("$[?(@.retentionClass == 'COMPANY_RECORDS')].years").value(10))
                .andExpect(jsonPath("$[?(@.retentionClass == 'MISC_RECORDS')].source").value("LEGAL_FLOOR"))
                .andExpect(jsonPath("$[?(@.retentionClass == 'MISC_RECORDS')].overrideIgnored").value(false))
                .andExpect(jsonPath("$[?(@.retentionClass == 'UNSET_RECORDS')].resolved").value(false));
        // the shorter override is ignored, and visible as such
        assertThat(as(owner, () -> retentionService.policies()).stream()
                .filter(p -> p.retentionClass().equals("CONTRACT_RECORDS")).findFirst().orElseThrow())
                .satisfies(p -> {
                    assertThat(p.source()).isEqualTo("LEGAL_FLOOR");
                    assertThat(p.overrideMonths()).isEqualTo(60L);
                    assertThat(p.overrideIgnored()).isTrue();
                    assertThat(p.retentionMonths()).isEqualTo(120L);
                });

        // ARCHIVED threshold: a tenant setting (default 0 = never)
        mvc.perform(put("/api/v1/core/settings/core.document.archive_after_months").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"level\":\"TENANT\",\"value\":12}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/core/document-retention/run").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.archived").value(4));
        assertThat(docStatus(tenant, kept)).isEqualTo("ARCHIVED");
        assertThat(docStatus(tenant, recent)).isEqualTo("ARCHIVED");
        assertThat(docStatus(tenant, unset)).isEqualTo("ARCHIVED");
    }

    @Test
    void purgesDueDocumentsUnlessOnLegalHold() throws Exception {
        UUID tenant = FIX.tenant("doc-ret");
        TestUser owner = FIX.owner(tenant);
        TestLegalParameters.define(tenant, "RETENTION.COMPANY_RECORDS_YEARS", 10);
        TestLegalParameters.define(tenant, "RETENTION.EMPLOYEE_FILE_YEARS", 5);
        UUID person = UUID.randomUUID();
        UUID oldRecord = doc(tenant, "COMPANY_RECORDS", null, "2010-03-01T00:00:00Z");   // due 2020
        UUID held = doc(tenant, "COMPANY_RECORDS", null, "2010-03-01T00:00:00Z");        // due, on hold
        UUID recent = doc(tenant, "COMPANY_RECORDS", null, "2024-03-01T00:00:00Z");      // due 2034
        UUID employeeFile = doc(tenant, "EMPLOYEE_FILE", person, "2012-03-01T00:00:00Z"); // anchor unknown: kept
        UUID unresolved = doc(tenant, "STATUTORY_REPORT", null, "2001-03-01T00:00:00Z");  // no parameter: kept

        mvc.perform(put("/api/v1/core/documents/" + held + "/legal-hold").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"\"}"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(put("/api/v1/core/documents/" + held + "/legal-hold").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Tranh chấp lao động số 12\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.legalHold").value(true));

        mvc.perform(post("/api/v1/core/document-retention/run").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.purged").value(1))
                .andExpect(jsonPath("$.heldBack").value(1));
        assertThat(docStatus(tenant, oldRecord)).isEqualTo("PURGED");
        assertThat(TestObjectStorage.contains(key(tenant, oldRecord))).isFalse();
        assertThat(docStatus(tenant, held)).isEqualTo("ACTIVE");
        assertThat(TestObjectStorage.contains(key(tenant, held))).isTrue();
        assertThat(docStatus(tenant, recent)).isEqualTo("ACTIVE");
        assertThat(ADMIN.queryForObject("""
                select (retention_due_at at time zone 'Asia/Ho_Chi_Minh')::date from core.document where id = ?""",
                LocalDate.class, recent)).isEqualTo(LocalDate.of(2034, 3, 1));
        assertThat(ADMIN.queryForObject("select retention_due_at is null from core.document where id = ?",
                Boolean.class, employeeFile)).isTrue();
        assertThat(ADMIN.queryForObject("select retention_due_at is null from core.document where id = ?",
                Boolean.class, unresolved)).isTrue();
        assertThat(ADMIN.queryForList("""
                select action from audit.audit_event where tenant_id = ? and object_type = 'document' and object_id = ?
                   and action in ('PURGE','LEGAL_HOLD')""", String.class, tenant, oldRecord)).containsExactly("PURGE");
        assertThat(ADMIN.queryForList("""
                select action from audit.audit_event where tenant_id = ? and object_type = 'document' and object_id = ?
                   and action = 'LEGAL_HOLD'""", String.class, tenant, held)).hasSize(1);
        // a purged document can no longer be downloaded
        mvc.perform(post("/api/v1/core/documents/" + oldRecord + "/download-link").with(as(owner)))
                .andExpect(status().is4xxClientError());

        // the owner module sets the employment end: due 5 years later → purged on the next run
        int n = TenantContext.callWith(new TenantContext(tenant, null, "test", null, null),
                () -> documentRetention.anchorSubject(person, "EMPLOYEE_FILE", LocalDate.of(2015, 6, 30)));
        assertThat(n).isEqualTo(1);
        mvc.perform(get("/api/v1/core/document-retention/due?withinDays=0").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == '" + employeeFile + "')]").exists());

        // release the hold: purged on the next run
        mvc.perform(post("/api/v1/core/documents/" + held + "/legal-hold/release").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Vụ việc đã kết thúc\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.legalHold").value(false));
        mvc.perform(post("/api/v1/core/document-retention/run").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.purged").value(2));
        assertThat(docStatus(tenant, held)).isEqualTo("PURGED");
        assertThat(docStatus(tenant, employeeFile)).isEqualTo("PURGED");

        mvc.perform(get("/api/v1/core/document-retention/policies").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.retentionClass == 'STATUTORY_REPORT')].resolved").value(false))
                .andExpect(jsonPath("$[?(@.retentionClass == 'COMPANY_RECORDS')].years").value(10));

        // without the permission
        TestUser plain = FIX.user(tenant, "plain@test.local");
        UUID role = FIX.role(tenant, "R", false, "core.audit.view");
        FIX.assign(plain, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        mvc.perform(post("/api/v1/core/document-retention/run").with(as(plain))).andExpect(status().isForbidden());
    }
}
