package vn.yourhrm.saas.internal.application.ops;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.ops.JobOpsStore;
import vn.yourhrm.saas.internal.infra.ops.JobOpsStore.DeadJob;
import vn.yourhrm.saas.internal.infra.ops.JobOpsStore.QueueCount;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Job queue operations of the operator back-office (role {@code PLATFORM_OPS}): queue health, DEAD jobs (the
 * dead-letter of the Phase-1 bus and of every other queue), replay or discard. A replayed job gets a fresh attempt
 * budget; consumers are idempotent (inbox dedupe), so a replay is safe, but a replayed bus delivery may now arrive
 * after newer events of the same aggregate. Each replay / discard needs a reason and is written to the platform audit
 * chain under the operator.
 */
@Service
public class JobOperationsService {

    public record Resolved(UUID tenantId, UUID jobId, String state) {
    }

    private static final int MAX_LIMIT = 500;

    private final JobOpsStore store;

    public JobOperationsService(JobOpsStore store) {
        this.store = store;
    }

    @PlatformTransactional(readOnly = true)
    public List<QueueCount> summary() {
        return store.summary();
    }

    @PlatformTransactional(readOnly = true)
    public List<DeadJob> dead(String queue, UUID tenantId, Integer limit) {
        int n = limit == null ? 50 : limit;
        if (n < 1 || n > MAX_LIMIT) {
            throw ApiException.unprocessable("invalid-limit", "limit is 1.." + MAX_LIMIT);
        }
        return store.dead(blankToNull(queue), tenantId, n);
    }

    @PlatformTransactional
    public Resolved replay(UUID tenantId, UUID jobId, String reason) {
        return resolve(tenantId, jobId, "REPLAY", reason);
    }

    @PlatformTransactional
    public Resolved discard(UUID tenantId, UUID jobId, String reason) {
        return resolve(tenantId, jobId, "DISCARD", reason);
    }

    private Resolved resolve(UUID tenantId, UUID jobId, String action, String reason) {
        if (PlatformContext.operatorId() == null) {
            throw new IllegalStateException("Job operations run for a signed-in operator only");
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required to " + action.toLowerCase()
                    + " a job");
        }
        try {
            return store.resolve(tenantId, jobId, action, reason.strip())
                    .map(state -> new Resolved(tenantId, jobId, state))
                    .orElseThrow(() -> ApiException.notFound("job", jobId));
        } catch (DataAccessException e) {
            if ("55000".equals(sqlState(e))) {
                throw ApiException.conflict("job-not-dead", "Only a DEAD job can be replayed or discarded");
            }
            throw e;
        }
    }

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException s && s.getSQLState() != null) {
                return s.getSQLState();
            }
        }
        return null;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
