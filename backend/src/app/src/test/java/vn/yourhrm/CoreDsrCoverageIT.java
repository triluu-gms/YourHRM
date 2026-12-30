package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.core.internal.application.CoreDsrCoverage;
import vn.yourhrm.core.internal.infra.EnvelopeCipher;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.ExportPart;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.Outcome;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.Request;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * P2C Dev7 (BR-SAAS-081): every table of {@code core} / {@code audit} with personal data is covered by Core's DSR
 * handler ({@link CoreDsrCoverage}), and the P2 additions (notification preferences, CUSTOM_RULE role assignments,
 * custom field values incl. P3, document versions with their malware scan, delegations, reorganisation mappings) are
 * exported and erased / retained with the end of the legal retention.
 */
class CoreDsrCoverageIT extends IntegrationTest {

    /** Columns that tie a row to a data subject (person, employment, user account). Actor columns *_by are not. */
    static final String SUBJECT_KEY = "^(person_id|employment_id|user_id|user_account_id|actor_id"
            + "|[a-z_]+_person_id|[a-z_]+_employment_id|[a-z_]+_user_id)$";

    /** Tables of the schemas with a subject key column or a pii:P2 / pii:P3 column or table comment. */
    static Set<String> personalTables(String... schemas) {
        return new TreeSet<>(ADMIN.queryForList("""
                select distinct n.nspname || '.' || t.relname
                  from pg_catalog.pg_class t
                  join pg_catalog.pg_namespace n on n.oid = t.relnamespace
                  join pg_catalog.pg_attribute a on a.attrelid = t.oid and a.attnum > 0 and not a.attisdropped
                 where n.nspname::text = any(?) and t.relkind in ('r', 'p') and not t.relispartition
                   and t.relname not like 'flyway%' and t.relname not in ('outbox_event', 'inbox_message')
                   and (a.attname ~ ? or col_description(t.oid, a.attnum) ~ '^pii:P[23]'
                        or obj_description(t.oid, 'pg_class') ~ 'pii:P[23]')""", String.class,
                (Object) schemas, SUBJECT_KEY));
    }

    static Set<String> existingTables(String... schemas) {
        return new TreeSet<>(ADMIN.queryForList("""
                select n.nspname || '.' || t.relname from pg_catalog.pg_class t
                  join pg_catalog.pg_namespace n on n.oid = t.relnamespace
                 where n.nspname::text = any(?) and t.relkind in ('r', 'p')""", String.class, (Object) schemas));
    }

    @Autowired
    List<DataSubjectRequestHandler> handlers;

    @Autowired
    EnvelopeCipher cipher;

    private DataSubjectRequestHandler core() {
        return handlers.stream().filter(h -> h.module().equals("core")).findFirst().orElseThrow();
    }

    private static <T> T inTenant(UUID tenant, java.util.concurrent.Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "dsr", null, null), call);
    }

    @Test
    void everyPersonalTableOfCoreAndAuditIsCoveredByTheDsrHandler() {
        Set<String> personal = personalTables("core", "audit");
        assertThat(personal).contains("core.user_account", "core.custom_field_value", "audit.audit_event");
        assertThat(CoreDsrCoverage.TABLES.keySet())
                .as("tables with personal data not covered by CoreDsrHandler (add them to CoreDsrCoverage)")
                .containsAll(personal);
        assertThat(existingTables("core", "audit")).as("CoreDsrCoverage names a table that does not exist")
                .containsAll(CoreDsrCoverage.TABLES.keySet());
    }

    @Test
    void exportsAndErasesTheP2DataAndReportsTheEndOfTheLegalRetention() throws Exception {
        UUID tenant = FIX.tenant("dsr-core-p2c");
        UUID le = FIX.legalEntity(tenant, "LE");
        UUID person = UUID.randomUUID();
        UUID employment = UUID.randomUUID();
        TestUser user = FIX.user(tenant, "tran.thi.b@test.local");
        TestUser delegate = FIX.user(tenant, "delegate@test.local");
        ADMIN.update("update core.user_account set person_id = ?, display_name = 'Trần Thị B' where tenant_id = ? and id = ?",
                person, tenant, user.userId());
        ADMIN.update("""
                insert into core.user_employment (tenant_id, employment_id, user_account_id, person_id, legal_entity_id,
                       hire_type, hire_date, status, ended_at)
                values (?, ?, ?, ?, ?, 'NEW', current_date - 800, 'ENDED', now())""", tenant, employment,
                user.userId(), person, le);
        UUID role = FIX.role(tenant, "HR_CUSTOM", false);
        ADMIN.update("""
                insert into core.role_assignment (tenant_id, user_id, role_id, scope_type, scope_ids, scope_rule,
                       valid_from)
                values (?, ?, ?, 'CUSTOM_RULE', '{}', '{"employeeCategoryCodes":["OFFICE"]}'::jsonb, current_date)""",
                tenant, user.userId(), role);
        ADMIN.update("""
                insert into core.approval_delegation (tenant_id, delegator_user_id, delegate_user_id, valid_from, valid_to)
                values (?, ?, ?, current_date, current_date + 7)""", tenant, user.userId(), delegate.userId());
        ADMIN.update("""
                insert into core.notification_preference (tenant_id, user_id, category, channels)
                values (?, ?, 'LEAVE', '{IN_APP,EMAIL}')""", tenant, user.userId());
        ADMIN.update("""
                insert into core.notification_user_setting (tenant_id, user_id, quiet_from, quiet_to)
                values (?, ?, '22:00', '07:00')""", tenant, user.userId());
        // custom fields on the person: a P2 text and a P3 value sealed with the person's key
        UUID textDef = Ids.newId();
        UUID secretDef = Ids.newId();
        ADMIN.update("""
                insert into core.custom_field_def (tenant_id, id, target_schema, target_table, field_code, label_vi,
                       data_type, pii_class)
                values (?, ?, 'hr', 'person', 'nickname', 'Biệt danh', 'TEXT', 'P2'),
                       (?, ?, 'hr', 'person', 'blood_group', 'Nhóm máu', 'TEXT', 'P3')""",
                tenant, textDef, tenant, secretDef);
        byte[] sealed = inTenant(tenant, () -> cipher.sealForSubject(tenant,
                new EnvelopeCipher.Subject("PERSON", person), "core.custom_field_value:" + secretDef + ":" + person,
                "O+"));
        ADMIN.update("""
                insert into core.custom_field_value (tenant_id, custom_field_def_id, target_schema, target_table,
                       target_id, value_text, value_enc)
                values (?, ?, 'hr', 'person', ?, 'Bé Bi', null), (?, ?, 'hr', 'person', ?, null, ?)""",
                tenant, textDef, person, tenant, secretDef, person, sealed);
        // a document about the person with a scanned version, due in 20 years
        LocalDate due = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).plusYears(20);
        UUID doc = Ids.newId();
        ADMIN.update("""
                insert into core.document (tenant_id, id, owner_module, owner_entity_type, subject_person_id,
                       document_type_code, title, retention_class, status, retention_due_at)
                values (?, ?, 'hr', 'hr.contract', ?, 'EVIDENCE', 'HĐLĐ', 'EMPLOYMENT_RECORD', 'ACTIVE',
                        (?::date)::timestamptz)""", tenant, doc, person, due.toString());
        ADMIN.update("""
                insert into core.document_version (tenant_id, document_id, version_no, object_key, file_name,
                       content_type, size_bytes, sha256, scan_status)
                values (?, ?, 1, ?, 'hdld-tran-thi-b.pdf', 'application/pdf', 10, ?, 'CLEAN')""", tenant, doc,
                tenant + "/hr/2026/" + doc, "0".repeat(64));
        ADMIN.update("""
                insert into audit.audit_event (tenant_id, actor_type, actor_id, action, object_schema, object_type, change)
                values (?, 'USER', ?, 'UPDATE', 'core', 'cost_centre', '{}')""", tenant, user.userId());
        TestLegalParameters.define(tenant, "RETENTION.AUDIT_SECURITY_YEARS", 2);
        TestLegalParameters.define(tenant, "RETENTION.AUDIT_GENERAL_YEARS", 5);
        TestLegalParameters.define(tenant, "RETENTION.ACCOUNTING_DOCUMENT_YEARS", 10);

        DataSubjectRequestHandler handler = core();
        Request req = new Request(UUID.randomUUID(), "DSR-P2C", "PERSON", person);
        ExportPart export = inTenant(tenant, () -> handler.export(req));
        assertThat(export.status()).isEqualTo(DataSubjectRequestHandler.DONE);
        Map<String, List<Map<String, Object>>> data = export.data();
        assertThat(data.get("core.role_assignment")).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("scope_type", "CUSTOM_RULE")
                        .satisfies(m -> assertThat((String) m.get("scope_rule")).contains("OFFICE")));
        assertThat(data.get("core.approval_delegation")).hasSize(1);
        assertThat(data.get("core.notification_preference")).hasSize(1);
        assertThat(data.get("core.notification_user_setting")).hasSize(1);
        assertThat(data.get("core.user_employment")).hasSize(1);
        assertThat(data.get("core.custom_field_value")).extracting(r -> r.get("field") + "=" + r.get("value"))
                .containsExactlyInAnyOrder("nickname=Bé Bi", "blood_group=O+");
        assertThat(data.get("core.document_version")).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("scan_status", "CLEAN")
                        .containsEntry("file_name", "hdld-tran-thi-b.pdf"));
        // every exported section is one the coverage marks EXPORTED
        assertThat(data.keySet().stream().filter(k -> !k.equals("core.summary")))
                .allSatisfy(k -> assertThat(CoreDsrCoverage.TABLES.get(k).export()).as(k)
                        .isEqualTo(CoreDsrCoverage.EXPORTED));

        Outcome erased = inTenant(tenant, () -> handler.erase(req));
        assertThat(erased.status()).isEqualTo(DataSubjectRequestHandler.RETAINED_LEGAL);
        // the latest end: the document's due date (after the audit retention of today's activity + 5 years)
        assertThat(erased.retainedUntil()).isEqualTo(due);
        assertThat(ADMIN.queryForObject("select count(*) from core.notification_preference where tenant_id = ?",
                Integer.class, tenant)).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from core.notification_user_setting where tenant_id = ?",
                Integer.class, tenant)).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from core.custom_field_value where tenant_id = ?",
                Integer.class, tenant)).isEqualTo(2);
        assertThat(ADMIN.queryForObject("select count(*) from core.role_assignment where tenant_id = ? and user_id = ?",
                Integer.class, tenant, user.userId())).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action in ('DSR_EXPORT', 'DSR_ERASE')
                   and object_id = ?""", Integer.class, tenant, req.requestId())).isEqualTo(2);

        // a legal hold leaves the end open
        ADMIN.update("update core.document set legal_hold = true, legal_hold_reason = 'Tranh chấp', legal_hold_set_at = now() where tenant_id = ?", tenant);
        Outcome held = inTenant(tenant, () -> handler.erase(new Request(UUID.randomUUID(), "DSR-P2C-2", "PERSON",
                person)));
        assertThat(held.status()).isEqualTo(DataSubjectRequestHandler.RETAINED_LEGAL);
        assertThat(held.retainedUntil()).isNull();
        assertThat(held.reason()).contains("legal hold");
    }
}
