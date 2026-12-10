package vn.yourhrm.saas.internal.infra.golive;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the go-live onboarding tables ({@code saas.golive_*}, migration {@code saas/V202612151000}), under the
 * tenant's RLS on the SaaS pool. Runs inside the caller's SaaS transaction.
 */
@Repository
public class GoLiveStore {

    public record Plan(UUID id, UUID legalEntityId, String legalEntityCode, LocalDate goLiveMonth, LocalDate cutoffDate,
            LocalDate taxYearStart, String status, List<String> skippedSteps, BigDecimal comparisonTolerance,
            String note, Instant lockedAt, UUID lockedByRunId, String lockedByRunNo, LocalDate lockedPeriodMonth,
            Instant createdAt, int version) {

        public boolean locked() {
            return "LOCKED".equals(status);
        }
    }

    public record ControlTotal(UUID id, String source, String metric, String grainKey, BigDecimal value,
            UUID enteredBy, Instant enteredAt) {
    }

    public record Note(UUID id, String checkCode, String grainKey, String explanation, UUID explainedBy,
            Instant explainedAt) {
    }

    public record ReconciliationRun(UUID id, UUID cutoverId, int runNo, String linesJson, String linesSha256,
            int lineCount, int differenceCount, int unexplainedCount, int blockerCount, String status,
            UUID hrSignedBy, Instant hrSignedAt, UUID financeSignedBy, Instant financeSignedAt, Instant createdAt,
            UUID createdBy) {
    }

    public record Batch(UUID id, UUID cutoverId, UUID legalEntityId, String batchNo, String reason, String status,
            UUID requestedBy, Instant submittedAt, UUID decidedBy, Instant decidedAt, String decisionNote,
            List<String> appliedLedgers, Instant appliedAt, Instant createdAt) {
    }

    public record Line(int lineNo, String ledger, String employeeNo, LocalDate month, String code, BigDecimal delta,
            String note) {
    }

    public record ComparisonNote(String employeeNo, String elementCode, String note, UUID notedBy, Instant notedAt) {
    }

    private static final String PLAN_COLS = """
            id, legal_entity_id, legal_entity_code, go_live_month, cutoff_date, tax_year_start, status, skipped_steps,
            comparison_tolerance, note, locked_at, locked_by_run_id, locked_by_run_no, locked_period_month, created_at,
            version""";

    private final SaasDb db;

    public GoLiveStore(SaasDb db) {
        this.db = db;
    }

    // ------------------------------------------------------------------------------------------------ plans

    public List<Plan> plans() {
        return db.jdbc().sql("select " + PLAN_COLS + " from saas.golive_cutover where tenant_id = :t"
                        + " order by go_live_month, legal_entity_code")
                .param("t", tenant()).query((rs, n) -> plan(rs)).list();
    }

    public Optional<Plan> plan(UUID id, boolean forUpdate) {
        return db.jdbc().sql("select " + PLAN_COLS + " from saas.golive_cutover where tenant_id = :t and id = :id"
                        + (forUpdate ? " for update" : ""))
                .param("t", tenant()).param("id", id).query((rs, n) -> plan(rs)).optional();
    }

    public Optional<Plan> planOf(UUID legalEntityId, boolean forUpdate) {
        return db.jdbc().sql("select " + PLAN_COLS + " from saas.golive_cutover where tenant_id = :t"
                        + " and legal_entity_id = :le" + (forUpdate ? " for update" : ""))
                .param("t", tenant()).param("le", legalEntityId).query((rs, n) -> plan(rs)).optional();
    }

    public boolean anyLocked() {
        return db.jdbc().sql("select exists (select 1 from saas.golive_cutover where tenant_id = :t and status = 'LOCKED')")
                .param("t", tenant()).query(Boolean.class).single();
    }

    public UUID insertPlan(UUID legalEntityId, String code, LocalDate goLive, List<String> skipped,
            BigDecimal tolerance, String note) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.golive_cutover (tenant_id, id, legal_entity_id, legal_entity_code, go_live_month,
                               cutoff_date, tax_year_start, skipped_steps, comparison_tolerance, note, created_by,
                               updated_by)
                        values (:t, :id, :le, :code, :g, :g - 1, date_trunc('year', cast(:g as date))::date,
                                cast(:skip as text[]), :tol, :note, :by, :by)""")
                .param("t", tenant()).param("id", id).param("le", legalEntityId).param("code", code)
                .param("g", goLive).param("skip", skipped.toArray(String[]::new)).param("tol", tolerance)
                .param("note", note).param("by", user()).update();
        return id;
    }

    public void updatePlan(UUID id, LocalDate goLive, List<String> skipped, BigDecimal tolerance, String note) {
        db.jdbc().sql("""
                        update saas.golive_cutover set go_live_month = :g, cutoff_date = :g - 1,
                               tax_year_start = date_trunc('year', cast(:g as date))::date,
                               skipped_steps = cast(:skip as text[]), comparison_tolerance = :tol, note = :note,
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("g", goLive).param("skip", skipped.toArray(String[]::new)).param("tol", tolerance)
                .param("note", note).param("by", user()).param("t", tenant()).param("id", id).update();
    }

    /** OPEN → LOCKED by the first approved REGULAR run; false when it was already locked. */
    public boolean lock(UUID id, UUID runId, String runNo, LocalDate periodMonth, UUID eventId) {
        return db.jdbc().sql("""
                        update saas.golive_cutover set status = 'LOCKED', locked_at = now(), locked_by_run_id = :run,
                               locked_by_run_no = :no, locked_period_month = :m, lock_event_id = :e,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'OPEN'""")
                .param("run", runId).param("no", runNo).param("m", periodMonth).param("e", eventId)
                .param("t", tenant()).param("id", id).update() == 1;
    }

    // ------------------------------------------------------------------------------------- control totals

    public List<ControlTotal> controlTotals(UUID cutoverId) {
        return db.jdbc().sql("""
                        select id, source, metric, grain_key, value, coalesce(updated_by, created_by), updated_at
                          from saas.golive_control_total where tenant_id = :t and cutover_id = :c
                         order by metric, grain_key""")
                .param("t", tenant()).param("c", cutoverId)
                .query((rs, n) -> new ControlTotal(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getBigDecimal(5), rs.getObject(6, UUID.class), instant(rs, 7)))
                .list();
    }

    public void upsertControlTotal(UUID cutoverId, UUID legalEntityId, String source, String metric, String grain,
            BigDecimal value) {
        db.jdbc().sql("""
                        insert into saas.golive_control_total (tenant_id, id, cutover_id, legal_entity_id, source, metric,
                               grain_key, value, created_by, updated_by)
                        values (:t, :id, :c, :le, :s, :m, :g, :v, :by, :by)
                        on conflict (tenant_id, cutover_id, metric, grain_key) do update
                           set source = excluded.source, value = excluded.value, updated_by = excluded.updated_by""")
                .param("t", tenant()).param("id", Ids.newId()).param("c", cutoverId).param("le", legalEntityId)
                .param("s", source).param("m", metric).param("g", grain).param("v", value).param("by", user())
                .update();
    }

    public int deleteControlTotal(UUID cutoverId, String metric, String grain) {
        return db.jdbc().sql("delete from saas.golive_control_total where tenant_id = :t and cutover_id = :c"
                        + " and metric = :m and grain_key = :g")
                .param("t", tenant()).param("c", cutoverId).param("m", metric).param("g", grain).update();
    }

    // -------------------------------------------------------------------------------------------- notes

    public List<Note> notes(UUID cutoverId) {
        return db.jdbc().sql("""
                        select id, check_code, grain_key, explanation, coalesce(updated_by, created_by), updated_at
                          from saas.golive_difference_note where tenant_id = :t and cutover_id = :c""")
                .param("t", tenant()).param("c", cutoverId)
                .query((rs, n) -> new Note(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getObject(5, UUID.class), instant(rs, 6)))
                .list();
    }

    public void upsertNote(UUID cutoverId, UUID legalEntityId, String check, String grain, String explanation) {
        db.jdbc().sql("""
                        insert into saas.golive_difference_note (tenant_id, id, cutover_id, legal_entity_id, check_code,
                               grain_key, explanation, created_by, updated_by)
                        values (:t, :id, :c, :le, :k, :g, :x, :by, :by)
                        on conflict (tenant_id, cutover_id, check_code, grain_key) do update
                           set explanation = excluded.explanation, updated_by = excluded.updated_by""")
                .param("t", tenant()).param("id", Ids.newId()).param("c", cutoverId).param("le", legalEntityId)
                .param("k", check).param("g", grain).param("x", explanation).param("by", user()).update();
    }

    // ------------------------------------------------------------------------------ reconciliation runs

    private static final String RUN_COLS = """
            id, cutover_id, run_no, lines::text, lines_sha256, line_count, difference_count, unexplained_count,
            blocker_count, status, hr_signed_by, hr_signed_at, finance_signed_by, finance_signed_at, created_at,
            created_by""";

    public List<ReconciliationRun> runs(UUID cutoverId) {
        return db.jdbc().sql("select " + RUN_COLS + " from saas.golive_reconciliation_run where tenant_id = :t"
                        + " and cutover_id = :c order by run_no desc")
                .param("t", tenant()).param("c", cutoverId).query((rs, n) -> run(rs)).list();
    }

    public Optional<ReconciliationRun> run(UUID id, boolean forUpdate) {
        return db.jdbc().sql("select " + RUN_COLS + " from saas.golive_reconciliation_run where tenant_id = :t"
                        + " and id = :id" + (forUpdate ? " for update" : ""))
                .param("t", tenant()).param("id", id).query((rs, n) -> run(rs)).optional();
    }

    public boolean signed(UUID cutoverId) {
        return db.jdbc().sql("""
                        select exists (select 1 from saas.golive_reconciliation_run
                                        where tenant_id = :t and cutover_id = :c and status = 'SIGNED')""")
                .param("t", tenant()).param("c", cutoverId).query(Boolean.class).single();
    }

    /** A new PENDING run; earlier PENDING / SIGNED runs of the plan become SUPERSEDED. */
    public UUID insertRun(UUID cutoverId, UUID legalEntityId, String linesJson, String sha, int lines,
            int differences, int unexplained, int blockers) {
        db.jdbc().sql("""
                        update saas.golive_reconciliation_run set status = 'SUPERSEDED', updated_by = :by
                         where tenant_id = :t and cutover_id = :c and status in ('PENDING', 'SIGNED')""")
                .param("by", user()).param("t", tenant()).param("c", cutoverId).update();
        int no = db.jdbc().sql("select coalesce(max(run_no), 0) + 1 from saas.golive_reconciliation_run"
                        + " where tenant_id = :t and cutover_id = :c")
                .param("t", tenant()).param("c", cutoverId).query(Integer.class).single();
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.golive_reconciliation_run (tenant_id, id, cutover_id, legal_entity_id, run_no,
                               lines, lines_sha256, line_count, difference_count, unexplained_count, blocker_count,
                               created_by, updated_by)
                        values (:t, :id, :c, :le, :no, cast(:lines as jsonb), :sha, :n, :d, :u, :b, :by, :by)""")
                .param("t", tenant()).param("id", id).param("c", cutoverId).param("le", legalEntityId)
                .param("no", no).param("lines", linesJson).param("sha", sha).param("n", lines)
                .param("d", differences).param("u", unexplained).param("b", blockers).param("by", user()).update();
        return id;
    }

    /** Records one signature ({@code role} HR or FINANCE); the run becomes SIGNED when both are there. */
    public void sign(UUID runId, String role) {
        String col = "HR".equals(role) ? "hr" : "finance";
        db.jdbc().sql("update saas.golive_reconciliation_run set " + col + "_signed_by = :by, " + col
                        + "_signed_at = now(), updated_by = :by,"
                        + " status = case when (" + ("HR".equals(role) ? "finance" : "hr")
                        + "_signed_by is not null) then 'SIGNED' else status end"
                        + " where tenant_id = :t and id = :id")
                .param("by", user()).param("t", tenant()).param("id", runId).update();
    }

    // ------------------------------------------------------------------------------- adjustment batches

    private static final String BATCH_COLS = """
            id, cutover_id, legal_entity_id, batch_no, reason, status, requested_by, submitted_at, decided_by,
            decided_at, decision_note, applied_ledgers, applied_at, created_at""";

    public UUID insertBatch(UUID cutoverId, UUID legalEntityId, String reason) {
        UUID id = Ids.newId();
        int n = db.jdbc().sql("select count(*) + 1 from saas.golive_adjustment_batch where tenant_id = :t")
                .param("t", tenant()).query(Integer.class).single();
        db.jdbc().sql("""
                        insert into saas.golive_adjustment_batch (tenant_id, id, cutover_id, legal_entity_id, batch_no,
                               reason, requested_by, created_by, updated_by)
                        values (:t, :id, :c, :le, :no, :r, :by, :by, :by)""")
                .param("t", tenant()).param("id", id).param("c", cutoverId).param("le", legalEntityId)
                .param("no", "OBADJ-%04d".formatted(n)).param("r", reason).param("by", user()).update();
        return id;
    }

    public void insertLine(UUID batchId, Line l) {
        db.jdbc().sql("""
                        insert into saas.golive_adjustment_line (tenant_id, id, batch_id, line_no, ledger, employee_no,
                               balance_month, code, delta, note, created_by)
                        values (:t, :id, :b, :no, :l, :e, :m, :c, :d, :n, :by)""")
                .param("t", tenant()).param("id", Ids.newId()).param("b", batchId).param("no", l.lineNo())
                .param("l", l.ledger()).param("e", l.employeeNo()).param("m", l.month()).param("c", l.code())
                .param("d", l.delta()).param("n", l.note()).param("by", user()).update();
    }

    public List<Batch> batches(UUID cutoverId) {
        return db.jdbc().sql("select " + BATCH_COLS + " from saas.golive_adjustment_batch where tenant_id = :t"
                        + " and cutover_id = :c order by created_at desc")
                .param("t", tenant()).param("c", cutoverId).query((rs, n) -> batch(rs)).list();
    }

    public Optional<Batch> batch(UUID id, boolean forUpdate) {
        return db.jdbc().sql("select " + BATCH_COLS + " from saas.golive_adjustment_batch where tenant_id = :t"
                        + " and id = :id" + (forUpdate ? " for update" : ""))
                .param("t", tenant()).param("id", id).query((rs, n) -> batch(rs)).optional();
    }

    public List<Line> lines(UUID batchId) {
        return db.jdbc().sql("""
                        select line_no, ledger, employee_no, balance_month, code, delta, note
                          from saas.golive_adjustment_line where tenant_id = :t and batch_id = :b order by line_no""")
                .param("t", tenant()).param("b", batchId)
                .query((rs, n) -> new Line(rs.getInt(1), rs.getString(2), rs.getString(3),
                        rs.getObject(4, LocalDate.class), rs.getString(5), rs.getBigDecimal(6), rs.getString(7)))
                .list();
    }

    public void submitBatch(UUID id) {
        db.jdbc().sql("""
                        update saas.golive_adjustment_batch set status = 'SUBMITTED', submitted_at = now(),
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("by", user()).param("t", tenant()).param("id", id).update();
    }

    public void decideBatch(UUID id, String status, String note) {
        db.jdbc().sql("""
                        update saas.golive_adjustment_batch set status = :s, decided_by = :by, decided_at = now(),
                               decision_note = :n, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("n", note).param("by", user()).param("t", tenant()).param("id", id)
                .update();
    }

    /** Adds {@code ledger} to the applied ledgers; the batch is APPLIED once {@code all} are. */
    public void markApplied(UUID id, String ledger, List<String> all) {
        db.jdbc().sql("""
                        update saas.golive_adjustment_batch
                           set applied_ledgers = array(select distinct unnest(applied_ledgers || array[cast(:l as text)])
                                                        order by 1),
                               version = version + 1
                         where tenant_id = :t and id = :id and not (cast(:l as text) = any(applied_ledgers))""")
                .param("l", ledger).param("t", tenant()).param("id", id).update();
        db.jdbc().sql("""
                        update saas.golive_adjustment_batch set status = 'APPLIED', applied_at = now()
                         where tenant_id = :t and id = :id and status = 'APPROVED'
                           and applied_ledgers @> cast(:all as text[])""")
                .param("t", tenant()).param("id", id).param("all", all.toArray(String[]::new)).update();
    }

    // ------------------------------------------------------------------------------------ comparison notes

    public List<ComparisonNote> comparisonNotes(UUID runId) {
        return db.jdbc().sql("""
                        select employee_no, element_code, note, coalesce(updated_by, created_by), updated_at
                          from saas.golive_comparison_note where tenant_id = :t and run_id = :r""")
                .param("t", tenant()).param("r", runId)
                .query((rs, n) -> new ComparisonNote(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), instant(rs, 5)))
                .list();
    }

    public void upsertComparisonNote(UUID cutoverId, UUID legalEntityId, UUID runId, String employeeNo,
            String element, String note) {
        db.jdbc().sql("""
                        insert into saas.golive_comparison_note (tenant_id, id, cutover_id, legal_entity_id, run_id,
                               employee_no, element_code, note, created_by, updated_by)
                        values (:t, :id, :c, :le, :r, :e, :el, :n, :by, :by)
                        on conflict (tenant_id, run_id, employee_no, element_code) do update
                           set note = excluded.note, updated_by = excluded.updated_by""")
                .param("t", tenant()).param("id", Ids.newId()).param("c", cutoverId).param("le", legalEntityId)
                .param("r", runId).param("e", employeeNo).param("el", element).param("n", note).param("by", user())
                .update();
    }

    // ------------------------------------------------------------------------------------------- helpers

    private static Plan plan(ResultSet rs) throws SQLException {
        return new Plan(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getObject(4, LocalDate.class), rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class),
                rs.getString(7), texts(rs.getArray(8)), rs.getBigDecimal(9), rs.getString(10), instant(rs, 11),
                rs.getObject(12, UUID.class), rs.getString(13), rs.getObject(14, LocalDate.class), instant(rs, 15),
                rs.getInt(16));
    }

    private static ReconciliationRun run(ResultSet rs) throws SQLException {
        return new ReconciliationRun(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                rs.getString(4), rs.getString(5), rs.getInt(6), rs.getInt(7), rs.getInt(8), rs.getInt(9),
                rs.getString(10), rs.getObject(11, UUID.class), instant(rs, 12), rs.getObject(13, UUID.class),
                instant(rs, 14), instant(rs, 15), rs.getObject(16, UUID.class));
    }

    private static Batch batch(ResultSet rs) throws SQLException {
        return new Batch(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getObject(7, UUID.class), instant(rs, 8),
                rs.getObject(9, UUID.class), instant(rs, 10), rs.getString(11), texts(rs.getArray(12)),
                instant(rs, 13), instant(rs, 14));
    }

    private static List<String> texts(Array a) throws SQLException {
        return a == null ? List.of() : Arrays.stream((Object[]) a.getArray()).map(String::valueOf).toList();
    }

    private static Instant instant(ResultSet rs, int col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
