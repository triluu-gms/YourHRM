package vn.yourhrm.saas.internal.infra.lifecycle;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;

/**
 * The tenant data lifecycle on the operator pool ({@code yhrm_platform}): full exports, purge runs and legal holds of
 * every tenant ({@code platform_all} policies), and the SECURITY DEFINER functions that read and purge one tenant's
 * rows in every module schema ({@code saas.tenant_data_tables}, {@code saas.export_tenant_rows},
 * {@code saas.tenant_row_counts}, {@code saas.purge_tenant_rows}). Every statement names ONE tenant.
 */
@Repository
public class LifecycleStore {

    /** A tenant table with its export / purge policy and FK purge level. */
    public record DataTable(String name, boolean exportable, boolean purgeable, int purgeLevel, boolean hasId) {
    }

    public record ColumnInfo(String name, String type, boolean nullable, String description, boolean exported) {
    }

    public record RowCount(String table, long rows, boolean exportable, boolean purgeable, int purgeLevel) {
    }

    public record ExportRow(UUID id, UUID tenantId, String triggerType, String status, UUID requestedByUser,
            UUID requestedByOperator, String reason, Instant requestedAt, Instant dueAt, Instant startedAt,
            Instant completedAt, int attempts, String formatVersion, String objectKey, String fileName, String sha256,
            Long sizeBytes, Integer tableCount, Long rowCount, Integer documentCount, Instant expiresAt,
            int downloadCount, Instant lastDownloadedAt, String error, boolean hasPassphrase, Boolean complete,
            List<String> omittedColumns, List<String> decryptedColumns, List<ExcludedColumn> excludedColumns) {
    }

    /** A column left out of the export by design (SAAS-P2C-01/02): {@code schema.table.column} and its reason. */
    public record ExcludedColumn(String column, String reason) {
    }

    public record PurgeRun(UUID id, UUID tenantId, String status, String reason, UUID plannedBy, Instant plannedAt,
            UUID approvedBy, Instant approvedAt, Instant startedAt, Instant finishedAt, String plan, String deleted,
            long totalDeleted, Integer objectsDeleted, String identityStatus, Integer keysDestroyed,
            String certificate, String certificateSha256, String error, String windowTicket) {
    }

    public record Hold(UUID id, UUID tenantId, String scope, String dataCategory, String subjectType, UUID subjectId,
            String reason, String reference, String placedByType, UUID placedBy, Instant placedAt,
            Instant releasedAt, UUID releasedBy, String releaseReason) {
    }

    static final String EXPORT_COLS = """
            id, tenant_id, trigger_type, status, requested_by_user, requested_by_operator, reason, requested_at, due_at,
            started_at, completed_at, attempts, format_version, object_key, file_name, sha256, size_bytes, table_count,
            row_count, document_count, expires_at, download_count, last_downloaded_at, error, passphrase_enc is not null,
            complete, omitted_columns, decrypted_columns,
            (select array_agg((e ->> 'column') || ' ' || (e ->> 'reason') order by e ->> 'column')
               from jsonb_array_elements(excluded_columns) e)
            """;

    static final String PURGE_COLS = """
            id, tenant_id, status, reason, planned_by, planned_at, approved_by, approved_at, started_at, finished_at,
            plan::text, deleted::text, total_deleted, objects_deleted, identity_status, keys_destroyed,
            certificate::text, certificate_sha256, error, window_ticket
            """;

    static final String HOLD_COLS = """
            id, tenant_id, scope, data_category, subject_type, subject_id, reason, reference, placed_by_type, placed_by,
            placed_at, released_at, released_by, release_reason
            """;

    private final PlatformDb db;

    public LifecycleStore(PlatformDb db) {
        this.db = db;
    }

    // ============================================================================================ tables

    public List<DataTable> tables() {
        return db.jdbc().sql("""
                        select table_name, exportable, purgeable, purge_level, has_id from saas.tenant_data_tables()""")
                .query((rs, n) -> new DataTable(rs.getString(1), rs.getBoolean(2), rs.getBoolean(3), rs.getInt(4),
                        rs.getBoolean(5)))
                .list();
    }

    public List<ColumnInfo> columns(String table) {
        return db.jdbc().sql("""
                        select column_name, data_type, nullable, description, exported
                          from saas.tenant_export_columns(:t)""")
                .param("t", table)
                .query((rs, n) -> new ColumnInfo(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getString(4),
                        rs.getBoolean(5)))
                .list();
    }

    public String tableComment(String table) {
        return db.jdbc().sql("select saas.tenant_table_comment(:t)").param("t", table)
                .query(String.class).optional().orElse(null);
    }

    /**
     * Streams one page of {@code tenant}'s rows of {@code table} (ordered by id, after {@code after}) to {@code sink}
     * (json text, id); returns how many were read.
     */
    public int rows(UUID tenant, String table, UUID after, Integer limit, BiConsumer<String, UUID> sink) {
        return rows(tenant, table, after, limit, List.of(), sink);
    }

    /**
     * As above, leaving out {@code excluded} columns as well (SAAS-P2C-01/02: declared secrets, whatever their type;
     * {@code *_bidx} columns are always left out by the function).
     */
    public int rows(UUID tenant, String table, UUID after, Integer limit, List<String> excluded,
            BiConsumer<String, UUID> sink) {
        int[] n = {0};
        db.jdbc().sql("""
                        select r::text, r ->> 'id'
                          from saas.export_tenant_rows(:tenant, :t, :after, :limit, :excluded) r""")
                .param("tenant", tenant).param("t", table).param("after", after).param("limit", limit)
                .param("excluded", excluded.toArray(String[]::new))
                .query((ResultSet rs) -> {
                    String id = rs.getString(2);
                    sink.accept(rs.getString(1), id == null ? null : UUID.fromString(id));
                    n[0]++;
                });
        return n[0];
    }

    public List<RowCount> rowCounts(UUID tenant) {
        return db.jdbc().sql("""
                        select table_name, row_count, exportable, purgeable, purge_level
                          from saas.tenant_row_counts(:t)""")
                .param("t", tenant)
                .query((rs, n) -> new RowCount(rs.getString(1), rs.getLong(2), rs.getBoolean(3), rs.getBoolean(4),
                        rs.getInt(5)))
                .list();
    }

    public long purgeBatch(UUID tenant, String table, Integer limit) {
        return db.jdbc().sql("select saas.purge_tenant_rows(:tenant, :t, :limit)")
                .param("tenant", tenant).param("t", table).param("limit", limit).query(Long.class).single();
    }

    public boolean purgeWindowOpen() {
        return Boolean.TRUE.equals(db.jdbc().sql("select saas.purge_window_open()").query(Boolean.class).single());
    }

    public boolean tryLock(String key) {
        return Boolean.TRUE.equals(db.jdbc().sql("select pg_try_advisory_xact_lock(hashtextextended(:k, 0))")
                .param("k", key).query(Boolean.class).single());
    }

    // ============================================================================================ exports

    public UUID insertExport(UUID tenant, String trigger, UUID user, UUID operator, String reason, Instant dueAt) {
        return db.jdbc().sql("""
                        insert into saas.tenant_export (tenant_id, trigger_type, requested_by_user,
                               requested_by_operator, reason, due_at)
                        values (:t, :trigger, :user, :op, :reason, :due) returning id""")
                .param("t", tenant).param("trigger", trigger).param("user", user).param("op", operator)
                .param("reason", reason).param("due", Timestamp.from(dueAt)).query(UUID.class).single();
    }

    /** The open (REQUESTED / RUNNING) export of the tenant, if any. */
    public Optional<ExportRow> openExport(UUID tenant) {
        return db.jdbc().sql("select " + EXPORT_COLS + """
                         from saas.tenant_export where tenant_id = :t and status in ('REQUESTED', 'RUNNING')
                         order by requested_at limit 1""")
                .param("t", tenant).query(LifecycleStore::export).optional();
    }

    public List<ExportRow> exports(UUID tenant) {
        return db.jdbc().sql("select " + EXPORT_COLS
                        + " from saas.tenant_export where tenant_id = :t order by requested_at desc limit 50")
                .param("t", tenant).query(LifecycleStore::export).list();
    }

    /** Every tenant's exports (operator overview), open first. */
    public List<ExportRow> allExports(String status, int limit) {
        return db.jdbc().sql("select " + EXPORT_COLS + """
                         from saas.tenant_export where (cast(:s as text) is null or status = :s)
                         order by (status in ('REQUESTED','RUNNING','FAILED')) desc, requested_at desc limit :n""")
                .param("s", status).param("n", limit).query(LifecycleStore::export).list();
    }

    public Optional<ExportRow> export(UUID tenant, UUID id) {
        return db.jdbc().sql("select " + EXPORT_COLS + " from saas.tenant_export where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", id).query(LifecycleStore::export).optional();
    }

    /**
     * Claims the oldest REQUESTED export, or a RUNNING one whose worker stopped ({@code stale} before), and marks it
     * RUNNING with one more attempt.
     */
    public Optional<ExportRow> claimExport(Instant staleBefore, int maxAttempts) {
        Optional<UUID[]> key = db.jdbc().sql("""
                        select tenant_id, id from saas.tenant_export
                         where (status = 'REQUESTED' or (status = 'RUNNING' and updated_at < :stale))
                           and attempts < :max
                         order by requested_at for update skip locked limit 1""")
                .param("stale", Timestamp.from(staleBefore)).param("max", maxAttempts)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional();
        key.ifPresent(k -> db.jdbc().sql("""
                        update saas.tenant_export set status = 'RUNNING', attempts = attempts + 1,
                               started_at = coalesce(started_at, now()), error = null, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", k[0]).param("id", k[1]).update());
        return key.flatMap(k -> export(k[0], k[1]));
    }

    /** RUNNING exports that used up their attempts become FAILED. */
    public int failExhausted(int maxAttempts) {
        return db.jdbc().sql("""
                        update saas.tenant_export set status = 'FAILED', error = coalesce(error, 'no attempt left'),
                               version = version + 1
                         where status in ('REQUESTED', 'RUNNING') and attempts >= :max
                           and updated_at < now() - interval '1 hour'""")
                .param("max", maxAttempts).update();
    }

    public void heartbeat(UUID tenant, UUID id) {
        db.jdbc().sql("update saas.tenant_export set updated_at = now() where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", id).update();
    }

    public void exportReady(UUID tenant, UUID id, String formatVersion, String objectKey, String fileName,
            String sha256, long size, int tables, long rows, int documents, byte[] passphraseEnc, Instant expiresAt,
            List<String> omitted, List<String> decrypted, List<ExcludedColumn> excluded) {
        db.jdbc().sql("""
                        update saas.tenant_export
                           set status = 'READY', completed_at = now(), format_version = :fv, object_key = :k,
                               file_name = :f, sha256 = :sha, size_bytes = :size, table_count = :tables,
                               row_count = :rows, document_count = :docs, passphrase_enc = :p, expires_at = :exp,
                               complete = :complete, omitted_columns = :omitted, decrypted_columns = :decrypted,
                               excluded_columns = cast(:excluded as jsonb), error = null, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("complete", omitted.isEmpty()).param("omitted", omitted.toArray(String[]::new))
                .param("decrypted", decrypted.toArray(String[]::new)).param("excluded", toJson(excluded))
                .param("fv", formatVersion).param("k", objectKey).param("f", fileName).param("sha", sha256)
                .param("size", size).param("tables", tables).param("rows", rows).param("docs", documents)
                .param("p", passphraseEnc).param("exp", Timestamp.from(expiresAt)).param("t", tenant).param("id", id)
                .update();
    }

    public void exportFailed(UUID tenant, UUID id, String error, boolean last) {
        db.jdbc().sql("""
                        update saas.tenant_export set status = case when :last then 'FAILED' else 'REQUESTED' end,
                               error = :e, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("last", last).param("e", error).param("t", tenant).param("id", id).update();
    }

    /** READY exports past their link expiry: EXPIRED, passphrase cleared; returns (tenant, object key). */
    public List<String[]> expireExports() {
        return db.jdbc().sql("""
                        update saas.tenant_export set status = 'EXPIRED', passphrase_enc = null, version = version + 1
                         where status = 'READY' and expires_at <= now()
                        returning tenant_id::text, object_key""")
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).list();
    }

    /** The sealed passphrase of a READY export ({@link ExportSecretCipher}), or null. */
    public byte[] passphrase(UUID tenant, UUID id) {
        return db.jdbc().sql("""
                        select passphrase_enc from saas.tenant_export
                         where tenant_id = :t and id = :id and status = 'READY'""")
                .param("t", tenant).param("id", id).query((rs, n) -> rs.getBytes(1)).optional().orElse(null);
    }

    public void countDownload(UUID tenant, UUID id) {
        db.jdbc().sql("""
                        update saas.tenant_export set download_count = download_count + 1, last_downloaded_at = now()
                         where tenant_id = :t and id = :id""")
                .param("t", tenant).param("id", id).update();
    }

    /** At the purge: the archives are gone, the evidence rows stay. */
    public void closeExports(UUID tenant) {
        db.jdbc().sql("""
                        update saas.tenant_export set status = case when status = 'READY' then 'EXPIRED' else status end,
                               passphrase_enc = null, version = version + 1
                         where tenant_id = :t and (passphrase_enc is not null or status = 'READY')""")
                .param("t", tenant).update();
    }

    static ExportRow export(ResultSet rs, int n) throws SQLException {
        return new ExportRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getString(7),
                instant(rs, 8), instant(rs, 9), instant(rs, 10), instant(rs, 11), rs.getInt(12), rs.getString(13),
                rs.getString(14), rs.getString(15), rs.getString(16), rs.getObject(17, Long.class),
                rs.getObject(18, Integer.class), rs.getObject(19, Long.class),
                rs.getObject(20, Integer.class), instant(rs, 21), rs.getInt(22), instant(rs, 23),
                rs.getString(24), rs.getBoolean(25), rs.getObject(26, Boolean.class), texts(rs, 27), texts(rs, 28),
                excluded(texts(rs, 29)));
    }

    private static List<ExcludedColumn> excluded(List<String> pairs) {
        if (pairs == null) {
            return null;
        }
        return pairs.stream().map(p -> {
            int sp = p.indexOf(' ');
            return new ExcludedColumn(p.substring(0, sp), p.substring(sp + 1));
        }).toList();
    }

    /** The excluded columns as the jsonb array stored in {@code saas.tenant_export.excluded_columns}. */
    static String toJson(List<ExcludedColumn> excluded) {
        StringBuilder b = new StringBuilder("[");
        for (ExcludedColumn e : excluded) {
            if (!e.column().matches("[a-z0-9_.]+") || !e.reason().matches("[A-Z_]+")) {
                throw new IllegalArgumentException("excluded column name");
            }
            if (b.length() > 1) {
                b.append(',');
            }
            b.append("{\"column\":\"").append(e.column()).append("\",\"reason\":\"").append(e.reason())
                    .append("\"}");
        }
        return b.append(']').toString();
    }

    private static List<String> texts(ResultSet rs, int column) throws SQLException {
        java.sql.Array a = rs.getArray(column);
        return a == null ? null : List.of((String[]) a.getArray());
    }

    // ============================================================================================ purge runs

    public UUID insertPurgeRun(UUID tenant, String reason, UUID plannedBy, String planJson) {
        return db.jdbc().sql("""
                        insert into saas.tenant_purge_run (tenant_id, reason, planned_by, plan)
                        values (:t, :r, :by, cast(:plan as jsonb)) returning id""")
                .param("t", tenant).param("r", reason).param("by", plannedBy).param("plan", planJson)
                .query(UUID.class).single();
    }

    public Optional<PurgeRun> purgeRun(UUID tenant, UUID id) {
        return db.jdbc().sql("select " + PURGE_COLS + " from saas.tenant_purge_run where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", id).query(LifecycleStore::purge).optional();
    }

    public Optional<PurgeRun> lockPurgeRun(UUID tenant, UUID id) {
        return db.jdbc().sql("select " + PURGE_COLS
                        + " from saas.tenant_purge_run where tenant_id = :t and id = :id for update")
                .param("t", tenant).param("id", id).query(LifecycleStore::purge).optional();
    }

    public List<PurgeRun> purgeRuns(UUID tenant) {
        return db.jdbc().sql("select " + PURGE_COLS + """
                         from saas.tenant_purge_run where (cast(:t as uuid) is null or tenant_id = :t)
                         order by planned_at desc limit 100""")
                .param("t", tenant).query(LifecycleStore::purge).list();
    }

    public void purgeApproved(UUID tenant, UUID id, UUID approvedBy, String ticket) {
        db.jdbc().sql("""
                        update saas.tenant_purge_run set status = 'RUNNING', approved_by = :by, approved_at = now(),
                               started_at = now(), error = null, window_ticket = :ticket
                         where tenant_id = :t and id = :id""")
                .param("by", approvedBy).param("ticket", ticket).param("t", tenant).param("id", id).update();
    }

    public void purgeRestarted(UUID tenant, UUID id, String ticket) {
        db.jdbc().sql("""
                        update saas.tenant_purge_run set status = 'RUNNING', error = null, window_ticket = :ticket
                         where tenant_id = :t and id = :id""")
                .param("ticket", ticket).param("t", tenant).param("id", id).update();
    }

    /** The roles of the purge (D-dev2-11): superusers are refused, a window left open is reported. */
    public record RoleStatus(String ownerRole, boolean ownerSuperuser, String sessionRole, boolean sessionSuperuser,
            boolean purgerGranted) {
    }

    public RoleStatus roleStatus() {
        return db.jdbc().sql("""
                        select owner_role, owner_superuser, session_role, session_superuser, purger_granted
                          from saas.purge_role_status()""")
                .query((rs, n) -> new RoleStatus(rs.getString(1), rs.getBoolean(2), rs.getString(3),
                        rs.getBoolean(4), rs.getBoolean(5))).single();
    }

    /** The window ticket of a run (given at approval). */
    public String windowTicket(UUID tenant, UUID id) {
        return db.jdbc().sql("select window_ticket from saas.tenant_purge_run where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", id).query(String.class).optional().orElse(null);
    }

    public void purgeProgress(UUID tenant, UUID id, String deletedJson, long total) {
        db.jdbc().sql("""
                        update saas.tenant_purge_run set deleted = cast(:d as jsonb), total_deleted = :n
                         where tenant_id = :t and id = :id""")
                .param("d", deletedJson).param("n", total).param("t", tenant).param("id", id).update();
    }

    public void purgeFinished(UUID tenant, UUID id, String status, Integer objects, String identity, Integer keys,
            String certificate, String certificateSha, String error) {
        db.jdbc().sql("""
                        update saas.tenant_purge_run
                           set status = :s, finished_at = case when :s in ('COMPLETED','CANCELLED') then now() end,
                               objects_deleted = coalesce(:o, objects_deleted),
                               identity_status = coalesce(:i, identity_status),
                               keys_destroyed = coalesce(:k, keys_destroyed),
                               certificate = coalesce(cast(:c as jsonb), certificate),
                               certificate_sha256 = coalesce(:sha, certificate_sha256), error = :e
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("o", objects).param("i", identity).param("k", keys).param("c", certificate)
                .param("sha", certificateSha).param("e", error).param("t", tenant).param("id", id).update();
    }

    public void markPurged(UUID tenant) {
        db.jdbc().sql("update saas.tenant set purged_at = now() where id = :id").param("id", tenant).update();
    }

    static PurgeRun purge(ResultSet rs, int n) throws SQLException {
        return new PurgeRun(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getObject(5, UUID.class), instant(rs, 6), rs.getObject(7, UUID.class),
                instant(rs, 8), instant(rs, 9), instant(rs, 10), rs.getString(11), rs.getString(12), rs.getLong(13),
                rs.getObject(14, Integer.class), rs.getString(15),
                rs.getObject(16, Integer.class), rs.getString(17), rs.getString(18), rs.getString(19),
                rs.getString(20));
    }

    // ============================================================================================ tenants

    /** Tenant columns the lifecycle needs: state, terminated / purge dates, retention days. */
    public record TenantDates(UUID id, String slug, String state, Instant terminatedAt, Instant purgeDueAt,
            Instant purgedAt, Integer retentionDays, Instant stateChangedAt, boolean sandbox, Instant activatedAt) {
    }

    public Optional<TenantDates> tenantDates(UUID tenant) {
        return db.jdbc().sql("""
                        select id, slug, state, terminated_at, purge_due_at, purged_at, retention_days, state_changed_at,
                               is_sandbox, activated_at
                          from saas.tenant where id = :id""")
                .param("id", tenant).query(LifecycleStore::dates).optional();
    }

    /** TERMINATING tenants whose retention window ended (purge_due_at passed). */
    public List<TenantDates> retentionEnded() {
        return db.jdbc().sql("""
                        select id, slug, state, terminated_at, purge_due_at, purged_at, retention_days, state_changed_at,
                               is_sandbox, activated_at
                          from saas.tenant where state = 'TERMINATING' and purge_due_at <= now()
                           and not exists (select 1 from saas.legal_hold h where h.tenant_id = tenant.id
                                              and h.scope = 'TENANT' and h.released_at is null)
                         order by purge_due_at limit 100""")
                .query(LifecycleStore::dates).list();
    }

    public void setRetention(UUID tenant, Integer days, Instant purgeDueAt) {
        db.jdbc().sql("update saas.tenant set retention_days = :d, purge_due_at = :p where id = :id")
                .param("d", days).param("p", purgeDueAt == null ? null : Timestamp.from(purgeDueAt))
                .param("id", tenant).update();
    }

    static TenantDates dates(ResultSet rs, int n) throws SQLException {
        return new TenantDates(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), instant(rs, 4),
                instant(rs, 5), instant(rs, 6), rs.getObject(7, Integer.class), instant(rs, 8), rs.getBoolean(9),
                instant(rs, 10));
    }

    // ============================================================================================ legal holds

    public List<Hold> holds(UUID tenant, boolean activeOnly) {
        return db.jdbc().sql("select " + HOLD_COLS + """
                         from saas.legal_hold where tenant_id = :t and (not :a or released_at is null)
                         order by placed_at desc""")
                .param("t", tenant).param("a", activeOnly).query(LifecycleStore::hold).list();
    }

    public UUID insertHold(UUID tenant, String scope, String category, String subjectType, UUID subjectId,
            String reason, String reference, String byType, UUID by) {
        return db.jdbc().sql("""
                        insert into saas.legal_hold (tenant_id, scope, data_category, subject_type, subject_id, reason,
                               reference, placed_by_type, placed_by)
                        values (:t, :scope, :cat, :st, :sid, :r, :ref, :bt, :by) returning id""")
                .param("t", tenant).param("scope", scope).param("cat", category).param("st", subjectType)
                .param("sid", subjectId).param("r", reason).param("ref", reference).param("bt", byType)
                .param("by", by).query(UUID.class).single();
    }

    public int releaseHold(UUID tenant, UUID id, UUID by, String reason) {
        return db.jdbc().sql("""
                        update saas.legal_hold set released_at = now(), released_by = :by, release_reason = :r
                         where tenant_id = :t and id = :id and released_at is null""")
                .param("by", by).param("r", reason).param("t", tenant).param("id", id).update();
    }

    static Hold hold(ResultSet rs, int n) throws SQLException {
        return new Hold(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getObject(6, UUID.class), rs.getString(7), rs.getString(8), rs.getString(9),
                rs.getObject(10, UUID.class), instant(rs, 11), instant(rs, 12), rs.getObject(13, UUID.class),
                rs.getString(14));
    }

    // ============================================================================================ helpers

    public static Map<String, Long> asMap(List<RowCount> counts) {
        Map<String, Long> m = new LinkedHashMap<>();
        counts.forEach(c -> m.put(c.table(), c.rows()));
        return m;
    }

    static Instant instant(ResultSet rs, int col) throws SQLException {
        Timestamp ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }
}
