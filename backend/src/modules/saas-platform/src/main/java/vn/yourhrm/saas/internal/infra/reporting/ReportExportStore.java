package vn.yourhrm.saas.internal.infra.reporting;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Background report exports {@code saas.report_export} (BR-SAAS-053) and scheduled reports
 * {@code saas.report_schedule} (BR-SAAS-048). Tenant-side reads and writes go through the SaaS pool (RLS on the bound
 * tenant); the worker claims, finishes and expires across tenants on the platform pool (SKIP LOCKED).
 */
@Repository
public class ReportExportStore {

    /** One export; {@code parameters} is the request's JSON object as text. */
    public record ExportRow(UUID id, UUID tenantId, String reportCode, String kind, String parameters,
            List<String> columns, String format, String lang, String status, UUID requestedBy, UUID scheduleId,
            Instant requestedAt, Instant startedAt, Instant completedAt, String objectKey, String fileName,
            String mediaType, Integer rowCount, Long sizeBytes, String sha256, Instant expiresAt, int downloadCount,
            String errorCode, String error, int attempts) {
    }

    public record NewExport(String reportCode, String kind, String parameters, List<String> columns, String format,
            String lang, UUID requestedBy, UUID scheduleId) {
    }

    /** One schedule. */
    public record ScheduleRow(UUID id, UUID tenantId, String name, String reportCode, String parameters,
            List<String> columns, String format, String lang, String frequency, Integer dayOfWeek, Integer dayOfMonth,
            LocalTime runTime, String channel, UUID ownerUser, boolean active, Instant nextRunAt, Instant lastRunAt,
            UUID lastExportId, String lastStatus, Instant createdAt, Instant pausedAt, String pausedReason,
            UUID legalEntityId) {
    }

    public record ScheduleData(String name, String reportCode, String parameters, List<String> columns,
            String format, String lang, String frequency, Integer dayOfWeek, Integer dayOfMonth, LocalTime runTime,
            String channel, boolean active, Instant nextRunAt, UUID legalEntityId) {
    }

    static final String EXPORT_COLS = """
            id, tenant_id, report_code, kind, parameters::text, columns, format, lang, status, requested_by,
            schedule_id, requested_at, started_at, completed_at, object_key, file_name, media_type, row_count,
            size_bytes, sha256, expires_at, download_count, error_code, error, attempts
            """;

    static final String SCHEDULE_COLS = """
            id, tenant_id, name, report_code, parameters::text, columns, format, lang, frequency, day_of_week,
            day_of_month, run_time, channel, owner_user, active, next_run_at, last_run_at, last_export_id,
            last_status, created_at, paused_at, paused_reason, legal_entity_id
            """;

    private final SaasDb db;
    private final PlatformDb platform;

    public ReportExportStore(SaasDb db, PlatformDb platform) {
        this.db = db;
        this.platform = platform;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    // ============================================================================================ exports, tenant side

    public UUID insert(NewExport e) {
        return db.jdbc().sql("""
                        insert into saas.report_export (tenant_id, report_code, kind, parameters, columns, format,
                               lang, requested_by, schedule_id)
                        values (:t, :code, :kind, cast(:params as jsonb), cast(:cols as text[]), :format, :lang,
                                :by, :schedule)
                        returning id""")
                .param("t", tenant()).param("code", e.reportCode()).param("kind", e.kind())
                .param("params", e.parameters()).param("cols", textArray(e.columns())).param("format", e.format())
                .param("lang", e.lang()).param("by", e.requestedBy()).param("schedule", e.scheduleId())
                .query(UUID.class).single();
    }

    public Optional<ExportRow> export(UUID id) {
        return db.jdbc().sql("select " + EXPORT_COLS + " from saas.report_export where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(ReportExportStore::exportRow).optional();
    }

    /** The user's exports, newest first. */
    public List<ExportRow> exportsOf(UUID user, int limit) {
        return db.jdbc().sql("select " + EXPORT_COLS + """
                         from saas.report_export where tenant_id = :t and requested_by = :u
                        order by requested_at desc limit :n""")
                .param("t", tenant()).param("u", user).param("n", limit).query(ReportExportStore::exportRow).list();
    }

    public void countDownload(UUID id) {
        db.jdbc().sql("update saas.report_export set download_count = download_count + 1 where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).update();
    }

    // ============================================================================================ exports, worker

    /** Claims the oldest QUEUED export, or a RUNNING one whose worker stopped, and marks it RUNNING. */
    public Optional<ExportRow> claim(Instant staleBefore, int maxAttempts) {
        Optional<UUID[]> key = platform.jdbc().sql("""
                        select tenant_id, id from saas.report_export
                         where (status = 'QUEUED' or (status = 'RUNNING' and updated_at < :stale))
                           and attempts < :max
                         order by requested_at for update skip locked limit 1""")
                .param("stale", Timestamp.from(staleBefore)).param("max", maxAttempts)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional();
        key.ifPresent(k -> platform.jdbc().sql("""
                        update saas.report_export set status = 'RUNNING', attempts = attempts + 1,
                               started_at = coalesce(started_at, now()), error = null, error_code = null
                         where tenant_id = :t and id = :id""")
                .param("t", k[0]).param("id", k[1]).update());
        return key.flatMap(k -> platformExport(k[0], k[1]));
    }

    /** QUEUED / RUNNING exports that used up their attempts: FAILED. */
    public int failExhausted(int maxAttempts, Instant staleBefore) {
        return platform.jdbc().sql("""
                        update saas.report_export set status = 'FAILED', error_code = 'worker-stopped',
                               error = 'the export stopped ' || attempts || ' times', completed_at = now()
                         where status = 'RUNNING' and updated_at < :stale and attempts >= :max""")
                .param("stale", Timestamp.from(staleBefore)).param("max", maxAttempts).update();
    }

    public Optional<ExportRow> platformExport(UUID tenantId, UUID id) {
        return platform.jdbc().sql("select " + EXPORT_COLS
                        + " from saas.report_export where tenant_id = :t and id = :id")
                .param("t", tenantId).param("id", id).query(ReportExportStore::exportRow).optional();
    }

    public void ready(UUID tenantId, UUID id, String objectKey, String fileName, String mediaType, int rows,
            long size, String sha256, Instant expiresAt) {
        platform.jdbc().sql("""
                        update saas.report_export set status = 'READY', completed_at = now(), object_key = :key,
                               file_name = :fn, media_type = :mt, row_count = :rows, size_bytes = :size,
                               sha256 = :sha, expires_at = :exp
                         where tenant_id = :t and id = :id""")
                .param("t", tenantId).param("id", id).param("key", objectKey).param("fn", fileName)
                .param("mt", mediaType).param("rows", rows).param("size", size).param("sha", sha256)
                .param("exp", Timestamp.from(expiresAt)).update();
    }

    public void failed(UUID tenantId, UUID id, String code, String error) {
        platform.jdbc().sql("""
                        update saas.report_export set status = 'FAILED', completed_at = now(), error_code = :code,
                               error = :err
                         where tenant_id = :t and id = :id""")
                .param("t", tenantId).param("id", id).param("code", code).param("err", error).update();
    }

    /** READY exports past expiry become EXPIRED; returns (tenant, object key) of each. */
    public List<String[]> expire() {
        return platform.jdbc().sql("""
                        update saas.report_export set status = 'EXPIRED'
                         where status = 'READY' and expires_at <= now()
                        returning tenant_id::text, object_key""")
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).list();
    }

    // ============================================================================================ schedules, tenant

    public UUID insertSchedule(ScheduleData d, UUID owner) {
        return db.jdbc().sql("""
                        insert into saas.report_schedule (tenant_id, name, report_code, parameters, columns, format,
                               lang, frequency, day_of_week, day_of_month, run_time, channel, owner_user, active,
                               next_run_at, legal_entity_id, created_by, updated_by)
                        values (:t, :name, :code, cast(:params as jsonb), cast(:cols as text[]), :format, :lang,
                                :freq, :dow, :dom, :time, :channel, :owner, :active, :next, :le, :owner, :owner)
                        returning id""")
                .params(scheduleParams(d)).param("t", tenant()).param("owner", owner)
                .query(UUID.class).single();
    }

    public void updateSchedule(UUID id, ScheduleData d, UUID by) {
        db.jdbc().sql("""
                        update saas.report_schedule set name = :name, report_code = :code,
                               parameters = cast(:params as jsonb), columns = cast(:cols as text[]), format = :format,
                               lang = :lang, frequency = :freq, day_of_week = :dow, day_of_month = :dom,
                               run_time = :time, channel = :channel, active = :active, next_run_at = :next,
                               legal_entity_id = :le,
                               paused_at = case when :active then null else paused_at end,
                               paused_reason = case when :active then null else paused_reason end,
                               last_status = case when :active and last_status = 'PAUSED_OWNER_INELIGIBLE' then null
                                                  else last_status end,
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .params(scheduleParams(d)).param("t", tenant()).param("id", id).param("by", by).update();
    }

    public Optional<ScheduleRow> schedule(UUID id) {
        return db.jdbc().sql("select " + SCHEDULE_COLS
                        + " from saas.report_schedule where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(ReportExportStore::scheduleRow).optional();
    }

    public List<ScheduleRow> schedulesOf(UUID owner) {
        return db.jdbc().sql("select " + SCHEDULE_COLS + """
                         from saas.report_schedule where tenant_id = :t and owner_user = :u
                        order by created_at desc""")
                .param("t", tenant()).param("u", owner).query(ReportExportStore::scheduleRow).list();
    }

    // ============================================================================================ schedules, runner

    /** Locks the next due schedule (any tenant). */
    public Optional<ScheduleRow> claimDueSchedule(Instant now) {
        return platform.jdbc().sql("select " + SCHEDULE_COLS + """
                         from saas.report_schedule where active and next_run_at <= :now
                        order by next_run_at for update skip locked limit 1""")
                .param("now", Timestamp.from(now)).query(ReportExportStore::scheduleRow).optional();
    }

    /** Queues the schedule's export (as its owner) and moves the schedule to its next run. */
    public UUID queueScheduled(ScheduleRow s, Instant next) {
        UUID id = platform.jdbc().sql("""
                        insert into saas.report_export (tenant_id, report_code, kind, parameters, columns, format,
                               lang, requested_by, schedule_id)
                        values (:t, :code, 'REPORT', cast(:params as jsonb), cast(:cols as text[]), :format, :lang,
                                :by, :schedule)
                        returning id""")
                .param("t", s.tenantId()).param("code", s.reportCode()).param("params", s.parameters())
                .param("cols", textArray(s.columns())).param("format", s.format()).param("lang", s.lang())
                .param("by", s.ownerUser()).param("schedule", s.id()).query(UUID.class).single();
        platform.jdbc().sql("""
                        update saas.report_schedule set next_run_at = :next, last_run_at = now(),
                               last_export_id = :e, last_status = 'QUEUED'
                         where tenant_id = :t and id = :id""")
                .param("next", Timestamp.from(next)).param("e", id).param("t", s.tenantId()).param("id", s.id())
                .update();
        return id;
    }

    /**
     * D-dev2-14: the owner may no longer run the schedule; paused (never resumed automatically). False when it was
     * not active any more.
     */
    public boolean pauseOwnerIneligible(UUID tenantId, UUID scheduleId, String reason) {
        return platform.jdbc().sql("""
                        update saas.report_schedule set active = false, next_run_at = null, paused_at = now(),
                               paused_reason = :r, last_status = 'PAUSED_OWNER_INELIGIBLE', version = version + 1
                         where tenant_id = :t and id = :id and active""")
                .param("r", reason).param("t", tenantId).param("id", scheduleId).update() > 0;
    }

    /** D-dev2-16: the bound tenant's active schedules triggered by the payroll close of {@code legalEntityId}. */
    public List<ScheduleRow> payrollCloseSchedules(UUID legalEntityId) {
        return db.jdbc().sql("select " + SCHEDULE_COLS + """
                         from saas.report_schedule
                        where tenant_id = :t and frequency = 'ON_PAYROLL_CLOSE' and active and legal_entity_id = :le
                        order by created_at""")
                .param("t", tenant()).param("le", legalEntityId).query(ReportExportStore::scheduleRow).list();
    }

    /** Queues an event-driven schedule's export as its owner, in the bound tenant's transaction (saas pool). */
    public UUID queueTriggered(ScheduleRow s) {
        UUID id = db.jdbc().sql("""
                        insert into saas.report_export (tenant_id, report_code, kind, parameters, columns, format,
                               lang, requested_by, schedule_id)
                        values (:t, :code, 'REPORT', cast(:params as jsonb), cast(:cols as text[]), :format, :lang,
                                :by, :schedule)
                        returning id""")
                .param("t", tenant()).param("code", s.reportCode()).param("params", s.parameters())
                .param("cols", textArray(s.columns())).param("format", s.format()).param("lang", s.lang())
                .param("by", s.ownerUser()).param("schedule", s.id()).query(UUID.class).single();
        db.jdbc().sql("""
                        update saas.report_schedule set last_run_at = now(), last_export_id = :e, last_status = 'QUEUED'
                         where tenant_id = :t and id = :id""")
                .param("e", id).param("t", tenant()).param("id", s.id()).update();
        return id;
    }

    /** {@link #pauseOwnerIneligible} in the bound tenant's transaction (saas pool). */
    public boolean pauseOwnerIneligibleHere(UUID scheduleId, String reason) {
        return db.jdbc().sql("""
                        update saas.report_schedule set active = false, next_run_at = null, paused_at = now(),
                               paused_reason = :r, last_status = 'PAUSED_OWNER_INELIGIBLE', version = version + 1
                         where tenant_id = :t and id = :id and active""")
                .param("r", reason).param("t", tenant()).param("id", scheduleId).update() > 0;
    }

    /** The outcome of a scheduled export on its schedule. */
    public void scheduleOutcome(UUID tenantId, UUID scheduleId, UUID exportId, String status) {
        platform.jdbc().sql("""
                        update saas.report_schedule set last_status = :s
                         where tenant_id = :t and id = :id and last_export_id = :e""")
                .param("s", status).param("t", tenantId).param("id", scheduleId).param("e", exportId).update();
    }

    // ============================================================================================ helpers

    private static java.util.Map<String, Object> scheduleParams(ScheduleData d) {
        java.util.Map<String, Object> p = new java.util.HashMap<>();
        p.put("name", d.name());
        p.put("code", d.reportCode());
        p.put("params", d.parameters());
        p.put("cols", textArray(d.columns()));
        p.put("format", d.format());
        p.put("lang", d.lang());
        p.put("freq", d.frequency());
        p.put("dow", d.dayOfWeek());
        p.put("dom", d.dayOfMonth());
        p.put("time", java.sql.Time.valueOf(d.runTime()));
        p.put("channel", d.channel());
        p.put("active", d.active());
        p.put("next", d.nextRunAt() == null ? null : Timestamp.from(d.nextRunAt()));
        p.put("le", d.legalEntityId());
        return p;
    }

    /** A {@code text[]} literal; column keys are plain identifiers, quoted anyway. */
    static String textArray(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "{}";
        }
        List<String> quoted = new ArrayList<>(values.size());
        for (String v : values) {
            quoted.add('"' + v.replace("\\", "\\\\").replace("\"", "\\\"") + '"');
        }
        return "{" + String.join(",", quoted) + "}";
    }

    private static List<String> strings(Array a) throws SQLException {
        if (a == null) {
            return List.of();
        }
        return List.of((String[]) a.getArray());
    }

    private static Instant instant(ResultSet rs, int col) throws SQLException {
        Timestamp ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }

    private static Integer integer(ResultSet rs, int col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }

    static ExportRow exportRow(ResultSet rs, int n) throws SQLException {
        long size = rs.getLong(19);
        Long sizeBytes = rs.wasNull() ? null : size;
        return new ExportRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getString(5), strings(rs.getArray(6)), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getObject(10, UUID.class), rs.getObject(11, UUID.class), instant(rs, 12),
                instant(rs, 13), instant(rs, 14), rs.getString(15), rs.getString(16), rs.getString(17),
                integer(rs, 18), sizeBytes, rs.getString(20), instant(rs, 21), rs.getInt(22), rs.getString(23),
                rs.getString(24), rs.getInt(25));
    }

    static ScheduleRow scheduleRow(ResultSet rs, int n) throws SQLException {
        java.sql.Time time = rs.getTime(12);
        return new ScheduleRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getString(5), strings(rs.getArray(6)), rs.getString(7), rs.getString(8),
                rs.getString(9), integer(rs, 10), integer(rs, 11), time == null ? null : time.toLocalTime(),
                rs.getString(13), rs.getObject(14, UUID.class), rs.getBoolean(15), instant(rs, 16), instant(rs, 17),
                rs.getObject(18, UUID.class), rs.getString(19), instant(rs, 20), instant(rs, 21), rs.getString(22),
                rs.getObject(23, UUID.class));
    }
}
