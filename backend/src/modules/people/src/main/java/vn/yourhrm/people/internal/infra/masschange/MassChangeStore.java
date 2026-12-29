package vn.yourhrm.people.internal.infra.masschange;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Dev1 ppl-p2: {@code hr.mass_change_batch} / {@code hr.mass_change_item} (BR-PPL-036/039, NFR-PPL-004). Items are
 * written in bulk ({@code unnest}); progress is counted from the items. Must run inside a People transaction.
 */
@Component
public class MassChangeStore {

    public record Batch(UUID id, String kind, String title, UUID legalEntityId, String reasonCode,
            LocalDate effectiveDate, Map<String, Object> template, String signatoryName, String signatoryTitle,
            String comment, String status, UUID workflowInstanceId, UUID reorgPackageId, String reorgPackageCode,
            int totalCount, int appliedCount, int failedCount, int skippedCount, int runCount, Instant startedAt,
            Instant finishedAt, UUID submittedBy, Instant createdAt, int version) {
    }

    public record Item(UUID id, UUID batchId, UUID employmentId, Map<String, Object> target, UUID externalRef,
            String status, String errorCode, String errorMessage, UUID assignmentId, UUID decisionId, int attempts,
            Instant processedAt) {
    }

    /** One row to insert: per-employee overrides ({@code target}) and the Core mapping id (reorg). */
    public record NewItem(UUID employmentId, Map<String, Object> target, UUID externalRef, String status,
            String errorCode, String errorMessage) {
    }

    /** Item counts by status. */
    public record Progress(int total, int pending, int applied, int failed, int skipped) {
    }

    private final HrDb db;
    private final HrJson json;

    public MassChangeStore(HrDb db, HrJson json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    public void insertBatch(Batch b) {
        UUID actor = TenantContext.current().userAccountId();
        db.jdbc().sql("""
                        insert into hr.mass_change_batch (tenant_id, id, kind, title, legal_entity_id, reason_code,
                               effective_date, template, signatory_name, signatory_title, comment, status,
                               reorg_package_id, reorg_package_code, total_count, created_by, updated_by)
                        values (:t, :id, :kind, :title, :le, :reason, :eff, cast(:tpl as jsonb), :sn, :st, :cm,
                                :status, :pkg, :pkgCode, :total, :u, :u)""")
                .param("t", tenant()).param("id", b.id()).param("kind", b.kind()).param("title", b.title())
                .param("le", b.legalEntityId()).param("reason", b.reasonCode()).param("eff", b.effectiveDate())
                .param("tpl", json.write(b.template())).param("sn", b.signatoryName())
                .param("st", b.signatoryTitle()).param("cm", b.comment()).param("status", b.status())
                .param("pkg", b.reorgPackageId()).param("pkgCode", b.reorgPackageCode())
                .param("total", b.totalCount()).param("u", actor).update();
    }

    public void insertItems(UUID batchId, List<NewItem> items) {
        if (items.isEmpty()) {
            return;
        }
        // one JSON parameter (JdbcClient would expand Java arrays into IN lists)
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (NewItem i : items) {
            Map<String, Object> r = new java.util.LinkedHashMap<>();
            r.put("emp", i.employmentId().toString());
            r.put("target", i.target() == null ? Map.of() : i.target());
            r.put("ref", i.externalRef() == null ? null : i.externalRef().toString());
            r.put("status", i.status() == null ? "PENDING" : i.status());
            r.put("code", i.errorCode());
            r.put("msg", i.errorMessage());
            rows.add(r);
        }
        db.jdbc().sql("""
                        insert into hr.mass_change_item (tenant_id, batch_id, employment_id, target, external_ref,
                               status, error_code, error_message, created_by, updated_by)
                        select :t, :b, x.emp, coalesce(x.target, '{}'::jsonb), x.ref, x.status, x.code, x.msg, :u, :u
                          from jsonb_to_recordset(cast(:rows as jsonb))
                               as x(emp uuid, target jsonb, ref uuid, status text, code text, msg text)""")
                .param("t", tenant()).param("b", batchId).param("rows", json.write(rows))
                .param("u", TenantContext.current().userAccountId()).update();
    }

    public Optional<Batch> find(UUID id) {
        return db.jdbc().sql("select * from hr.mass_change_batch where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(this::batch).optional();
    }

    /** Locks the batch row until the transaction ends. */
    public Optional<Batch> lock(UUID id) {
        return db.jdbc().sql("select * from hr.mass_change_batch where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", id).query(this::batch).optional();
    }

    public Optional<Batch> findByPackage(UUID packageId) {
        return db.jdbc().sql("select * from hr.mass_change_batch where tenant_id = :t and reorg_package_id = :p")
                .param("t", tenant()).param("p", packageId).query(this::batch).optional();
    }

    public List<Batch> list(String status, int limit) {
        return db.jdbc().sql("""
                        select * from hr.mass_change_batch where tenant_id = :t
                           and (cast(:s as text) is null or status = :s)
                         order by created_at desc limit :lim""")
                .param("t", tenant()).param("s", status).param("lim", limit).query(this::batch).list();
    }

    public void setStatus(UUID id, String status) {
        db.jdbc().sql("""
                        update hr.mass_change_batch set status = :s, version = version + 1, updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("u", TenantContext.current().userAccountId()).param("t", tenant())
                .param("id", id).update();
    }

    public void submitted(UUID id, UUID workflowInstanceId) {
        db.jdbc().sql("""
                        update hr.mass_change_batch set status = 'PENDING_APPROVAL', workflow_instance_id = :wf,
                               submitted_by = :u, version = version + 1, updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("wf", workflowInstanceId).param("u", TenantContext.current().userAccountId())
                .param("t", tenant()).param("id", id).update();
    }

    public void started(UUID id) {
        db.jdbc().sql("""
                        update hr.mass_change_batch set status = 'RUNNING', started_at = now(), finished_at = null,
                               run_count = run_count + 1, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id).update();
    }

    public void finished(UUID id, Progress p) {
        db.jdbc().sql("""
                        update hr.mass_change_batch
                           set status = case when :failed > 0 then 'COMPLETED_WITH_ERRORS' else 'COMPLETED' end,
                               finished_at = now(), total_count = :total, applied_count = :applied,
                               failed_count = :failed, skipped_count = :skipped, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("failed", p.failed()).param("total", p.total()).param("applied", p.applied())
                .param("skipped", p.skipped()).param("t", tenant()).param("id", id).update();
    }

    public Progress progress(UUID batchId) {
        return db.jdbc().sql("""
                        select count(*), count(*) filter (where status = 'PENDING'),
                               count(*) filter (where status = 'APPLIED'), count(*) filter (where status = 'FAILED'),
                               count(*) filter (where status = 'SKIPPED')
                          from hr.mass_change_item where tenant_id = :t and batch_id = :b""")
                .param("t", tenant()).param("b", batchId)
                .query((rs, n) -> new Progress(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5)))
                .single();
    }

    public List<UUID> itemIds(UUID batchId, String status) {
        return db.jdbc().sql("""
                        select id from hr.mass_change_item where tenant_id = :t and batch_id = :b and status = :s
                         order by id""")
                .param("t", tenant()).param("b", batchId).param("s", status).query(UUID.class).list();
    }

    public List<Item> items(UUID batchId, String status, int offset, int limit) {
        return db.jdbc().sql("""
                        select * from hr.mass_change_item where tenant_id = :t and batch_id = :b
                           and (cast(:s as text) is null or status = :s)
                         order by id offset :off limit :lim""")
                .param("t", tenant()).param("b", batchId).param("s", status).param("off", offset)
                .param("lim", limit).query(this::itemRow).list();
    }

    public Optional<Item> item(UUID itemId) {
        return db.jdbc().sql("select * from hr.mass_change_item where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", itemId).query(this::itemRow).optional();
    }

    public Optional<Item> lockItem(UUID itemId) {
        return db.jdbc().sql("select * from hr.mass_change_item where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", itemId).query(this::itemRow).optional();
    }

    public void applied(UUID itemId, UUID assignmentId, UUID decisionId) {
        db.jdbc().sql("""
                        update hr.mass_change_item set status = 'APPLIED', assignment_id = :a, decision_id = :d,
                               error_code = null, error_message = null, attempts = attempts + 1, processed_at = now(),
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("a", assignmentId).param("d", decisionId).param("t", tenant()).param("id", itemId).update();
    }

    public void failed(UUID itemId, String code, String message) {
        db.jdbc().sql("""
                        update hr.mass_change_item set status = 'FAILED', error_code = :c, error_message = :m,
                               attempts = attempts + 1, processed_at = now(), version = version + 1
                         where tenant_id = :t and id = :id and status = 'PENDING'""")
                .param("c", code).param("m", message == null ? null
                        : message.length() > 1000 ? message.substring(0, 1000) : message)
                .param("t", tenant()).param("id", itemId).update();
    }

    /** FAILED rows back to PENDING for a re-run. */
    public int retryFailed(UUID batchId) {
        return db.jdbc().sql("""
                        update hr.mass_change_item set status = 'PENDING', version = version + 1
                         where tenant_id = :t and batch_id = :b and status = 'FAILED'""")
                .param("t", tenant()).param("b", batchId).update();
    }

    public void setTarget(UUID itemId, Map<String, Object> target) {
        db.jdbc().sql("""
                        update hr.mass_change_item set target = cast(:tg as jsonb), version = version + 1,
                               updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("tg", json.write(target)).param("u", TenantContext.current().userAccountId())
                .param("t", tenant()).param("id", itemId).update();
    }

    public void skip(UUID itemId) {
        db.jdbc().sql("""
                        update hr.mass_change_item set status = 'SKIPPED', version = version + 1, updated_by = :u
                         where tenant_id = :t and id = :id and status = 'FAILED'""")
                .param("u", TenantContext.current().userAccountId()).param("t", tenant()).param("id", itemId)
                .update();
    }

    private Batch batch(ResultSet rs, int n) throws SQLException {
        return new Batch(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("title"),
                rs.getObject("legal_entity_id", UUID.class), rs.getString("reason_code"),
                rs.getObject("effective_date", LocalDate.class), json.map(rs.getString("template")),
                rs.getString("signatory_name"), rs.getString("signatory_title"), rs.getString("comment"),
                rs.getString("status"), rs.getObject("workflow_instance_id", UUID.class),
                rs.getObject("reorg_package_id", UUID.class), rs.getString("reorg_package_code"),
                rs.getInt("total_count"), rs.getInt("applied_count"), rs.getInt("failed_count"),
                rs.getInt("skipped_count"), rs.getInt("run_count"), instant(rs, "started_at"),
                instant(rs, "finished_at"), rs.getObject("submitted_by", UUID.class), instant(rs, "created_at"),
                rs.getInt("version"));
    }

    private Item itemRow(ResultSet rs, int n) throws SQLException {
        return new Item(rs.getObject("id", UUID.class), rs.getObject("batch_id", UUID.class),
                rs.getObject("employment_id", UUID.class), json.map(rs.getString("target")),
                rs.getObject("external_ref", UUID.class), rs.getString("status"), rs.getString("error_code"),
                rs.getString("error_message"), rs.getObject("assignment_id", UUID.class),
                rs.getObject("decision_id", UUID.class), rs.getInt("attempts"), instant(rs, "processed_at"));
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
