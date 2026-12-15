package vn.yourhrm.saas.internal.infra.lifecycle;

import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The retention job of the bound tenant ({@code yhrm_app_saas} under RLS): effective policies (the tenant's override of
 * a category, else the global row), runs and their items, and the SaaS-owned DSR records it anonymises.
 */
@Repository
public class RetentionRunStore {

    /** An effective policy: retention / floor as ISO-8601 periods. */
    public record Policy(String category, String retentionPeriod, String legalFloor, String anchorEvent,
            String action, boolean tenantOverride, boolean applyEnabled) {
    }

    public record Run(UUID id, boolean dryRun, String triggerType, UUID requestedBy, LocalDate asOf, String status,
            Instant startedAt, Instant finishedAt, long eligible, long applied, long held, String error) {
    }

    public record Item(UUID id, String dataCategory, String module, String action, String anchorEvent,
            String retentionPeriod, LocalDate cutoff, String outcome, long eligible, long applied, long held,
            String detail) {
    }

    private final SaasDb db;

    public RetentionRunStore(SaasDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    public List<Policy> effectivePolicies() {
        return db.jdbc().sql("""
                        select distinct on (data_category) data_category, saas.retention_iso(retention_period),
                               saas.retention_iso(legal_floor), anchor_event, action, tenant_id = :t, apply_enabled
                          from saas.retention_policy
                         where tenant_id in (:t, sys.global_tenant_id())
                         order by data_category, (tenant_id = :t) desc""")
                .param("t", tenant())
                .query((rs, n) -> new Policy(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getBoolean(6), rs.getBoolean(7)))
                .list();
    }

    public UUID insertRun(boolean dryRun, String trigger, UUID by, LocalDate asOf) {
        return db.jdbc().sql("""
                        insert into saas.retention_run (tenant_id, dry_run, trigger_type, requested_by, as_of)
                        values (:t, :d, :tr, :by, :asOf) returning id""")
                .param("t", tenant()).param("d", dryRun).param("tr", trigger).param("by", by)
                .param("asOf", Date.valueOf(asOf)).query(UUID.class).single();
    }

    public void insertItem(UUID run, String category, String module, String action, String anchor, String period,
            LocalDate cutoff, String outcome, long eligible, long applied, long held, String detail) {
        db.jdbc().sql("""
                        insert into saas.retention_run_item (tenant_id, run_id, data_category, module, action,
                               anchor_event, retention_period, cutoff, outcome, eligible, applied, held, detail)
                        values (:t, :run, :cat, :m, :a, :anchor, :p, :cut, :o, :e, :ap, :h, :d)""")
                .param("t", tenant()).param("run", run).param("cat", category).param("m", module).param("a", action)
                .param("anchor", anchor).param("p", period).param("cut", Date.valueOf(cutoff)).param("o", outcome)
                .param("e", eligible).param("ap", applied).param("h", held).param("d", detail).update();
    }

    public void finishRun(UUID run, String status, long eligible, long applied, long held, String error) {
        db.jdbc().sql("""
                        update saas.retention_run set status = :s, finished_at = now(), eligible = :e, applied = :a,
                               held = :h, error = :err
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("e", eligible).param("a", applied).param("h", held).param("err", error)
                .param("t", tenant()).param("id", run).update();
    }

    public List<Run> runs(int limit) {
        return db.jdbc().sql("select " + RUN_COLS + " from saas.retention_run where tenant_id = :t "
                        + "order by started_at desc limit :n")
                .param("t", tenant()).param("n", limit).query(RetentionRunStore::run).list();
    }

    public Optional<Run> run(UUID id) {
        return db.jdbc().sql("select " + RUN_COLS + " from saas.retention_run where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(RetentionRunStore::run).optional();
    }

    public List<Item> items(UUID run) {
        return db.jdbc().sql("""
                        select id, data_category, module, action, anchor_event, retention_period, cutoff, outcome,
                               eligible, applied, held, detail
                          from saas.retention_run_item where tenant_id = :t and run_id = :r
                         order by data_category, module""")
                .param("t", tenant()).param("r", run)
                .query((rs, n) -> new Item(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getDate(7).toLocalDate(),
                        rs.getString(8), rs.getLong(9), rs.getLong(10), rs.getLong(11), rs.getString(12)))
                .list();
    }

    // ---------------------------------------------------------------- SaaS-owned records: closed DSRs

    /** Closed DSRs (COMPLETED / REJECTED) closed before {@code cutoff} that still hold free text. */
    public long[] dsrPastRetention(LocalDate cutoff, java.util.Set<UUID> heldSubjects, boolean apply) {
        String held = "{" + String.join(",", heldSubjects.stream().map(UUID::toString).toList()) + "}";
        String where = " " + """
                 where tenant_id = :t and status in ('COMPLETED','REJECTED')
                   and coalesce(completed_at, decided_at, updated_at) < cast(:cut as date)
                   and (description is not null or decision_note is not null)""";
        long eligible = db.jdbc().sql("select count(*) from saas.data_subject_request" + where)
                .param("t", tenant()).param("cut", Date.valueOf(cutoff)).query(Long.class).single();
        long heldCount = db.jdbc().sql("select count(*) from saas.data_subject_request" + where
                        + " and subject_id = any(cast(:held as uuid[]))")
                .param("t", tenant()).param("cut", Date.valueOf(cutoff)).param("held", held).query(Long.class)
                .single();
        long applied = 0;
        if (apply) {
            applied = db.jdbc().sql("update saas.data_subject_request set description = null, decision_note = null"
                            + where + " and not (subject_id = any(cast(:held as uuid[])))")
                    .param("t", tenant()).param("cut", Date.valueOf(cutoff)).param("held", held).update();
        }
        return new long[] {eligible, applied, heldCount};
    }

    static final String RUN_COLS = """
            id, dry_run, trigger_type, requested_by, as_of, status, started_at, finished_at, eligible, applied, held,
            error
            """;

    static Run run(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Run(rs.getObject(1, UUID.class), rs.getBoolean(2), rs.getString(3), rs.getObject(4, UUID.class),
                rs.getDate(5).toLocalDate(), rs.getString(6), LifecycleStore.instant(rs, 7),
                LifecycleStore.instant(rs, 8), rs.getLong(9), rs.getLong(10), rs.getLong(11), rs.getString(12));
    }
}
