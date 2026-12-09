package vn.yourhrm.saas.internal.infra.ops;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;

/**
 * The job queue as the operator back-office sees it ({@link PlatformDb}, inside a platform transaction with the
 * operator bound): only through the SECURITY DEFINER functions of migration {@code saas/V202612081700}, which return
 * metadata and, for {@code bus.Deliver}, the pointer; never a job's business payload.
 */
@Repository
public class JobOpsStore {

    public record QueueCount(String queue, String jobType, String state, long jobs, Instant oldest) {
    }

    /** A DEAD job. {@code pointer} is the {@code bus.Deliver} pointer JSON, {@code null} for other job types. */
    public record DeadJob(UUID tenantId, UUID id, String queue, String jobType, int attempts, String lastError,
            Instant createdAt, Instant finishedAt, @JsonRawValue String pointer) {
    }

    private final PlatformDb db;

    public JobOpsStore(PlatformDb db) {
        this.db = db;
    }

    public List<QueueCount> summary() {
        return db.jdbc().sql("select queue, job_type, state, jobs, oldest from saas.ops_job_summary()")
                .query((rs, n) -> new QueueCount(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant()))
                .list();
    }

    public List<DeadJob> dead(String queue, UUID tenantId, int limit) {
        return db.jdbc().sql("""
                        select tenant_id, id, queue, job_type, attempts, last_error, created_at, finished_at,
                               pointer::text
                          from saas.ops_dead_jobs(:q, :t, :n)""")
                .param("q", queue).param("t", tenantId).param("n", limit)
                .query((rs, n) -> new DeadJob(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getInt(5), rs.getString(6),
                        rs.getTimestamp(7).toInstant(),
                        rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant(), rs.getString(9)))
                .list();
    }

    /**
     * REPLAY or DISCARD a DEAD job, audited under the bound operator. Empty when there is no such job; the database
     * refuses (SQLSTATE 55000) a job that is not DEAD.
     */
    public Optional<String> resolve(UUID tenantId, UUID jobId, String action, String reason) {
        List<String> state = db.jdbc().sql("select saas.ops_resolve_dead_job(:t, :id, :a, :r)")
                .param("t", tenantId).param("id", jobId).param("a", action).param("r", reason)
                .query(String.class).list();
        return state.isEmpty() ? Optional.empty() : Optional.ofNullable(state.getFirst());
    }
}
