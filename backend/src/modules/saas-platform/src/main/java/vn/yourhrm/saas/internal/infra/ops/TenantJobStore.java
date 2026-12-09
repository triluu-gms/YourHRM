package vn.yourhrm.saas.internal.infra.ops;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * The bound tenant's own jobs ({@code saas.job}, RLS): metadata and progress only, never the payload.
 */
@Repository
public class TenantJobStore {

    public record JobRow(UUID id, String queue, String jobType, String state, int attempts, String progress,
            String lastError, Instant createdAt, Instant notBefore, Instant finishedAt) {
    }

    private static final String COLUMNS = """
            id, queue, job_type, state, attempts, progress::text, last_error, created_at, not_before, finished_at""";

    private final SaasDb db;

    public TenantJobStore(SaasDb db) {
        this.db = db;
    }

    public List<JobRow> list(String queue, String state, String jobType, int limit) {
        return db.jdbc().sql("select " + COLUMNS + """
                         from saas.job
                        where (cast(:q as text) is null or queue = :q)
                          and (cast(:s as text) is null or state = :s)
                          and (cast(:jt as text) is null or job_type = :jt)
                        order by created_at desc, id desc
                        limit :n""")
                .param("q", queue).param("s", state).param("jt", jobType).param("n", limit)
                .query(TenantJobStore::row).list();
    }

    public Optional<JobRow> find(UUID id, boolean forUpdate) {
        return db.jdbc().sql("select " + COLUMNS + " from saas.job where id = :id" + (forUpdate ? " for update" : ""))
                .param("id", id).query(TenantJobStore::row).optional();
    }

    public Optional<String> tenantState() {
        return db.jdbc().sql("select state from saas.tenant where id = sys.current_tenant_id()")
                .query(String.class).optional();
    }

    public void retry(UUID tenantId, UUID id, String note) {
        db.jdbc().sql("""
                        update saas.job set state = 'READY', attempts = 0, not_before = now(), finished_at = null,
                               heartbeat_at = null, worker_id = null,
                               last_error = left(coalesce(last_error || ' | ', '') || :note, 500)
                         where tenant_id = :t and id = :id""")
                .param("note", note).param("t", tenantId).param("id", id).update();
    }

    public void cancel(UUID tenantId, UUID id, String note) {
        db.jdbc().sql("""
                        update saas.job set state = 'CANCELLED', finished_at = now(),
                               last_error = left(coalesce(last_error || ' | ', '') || :note, 500)
                         where tenant_id = :t and id = :id""")
                .param("note", note).param("t", tenantId).param("id", id).update();
    }

    private static JobRow row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new JobRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getInt(5), rs.getString(6), rs.getString(7), rs.getTimestamp(8).toInstant(),
                rs.getTimestamp(9).toInstant(), rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant());
    }
}
