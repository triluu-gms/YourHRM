package vn.yourhrm.saas.internal.application.ops;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.application.mail.SaasMailService;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.ops.TenantJobStore;
import vn.yourhrm.saas.internal.infra.ops.TenantJobStore.JobRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The tenant's job monitor (US-SAAS-071, BR-SAAS-090): its own jobs on {@code saas.job} with type, state, progress,
 * attempts and error (never the payload); a job paused because of the tenant's state (SUSPENDED, ADR-0011 §6) is
 * flagged as such. Retry (FAILED / DEAD → READY with a fresh attempt budget) and cancel (READY / FAILED / PAUSED / DEAD
 * → CANCELLED) only for the job types configured as tenant-controllable ({@code yhrm.saas.jobs.tenant-retry},
 * {@code tenant-cancel}); the operator's view is {@code /api/v1/platform/ops/jobs/*}.
 */
@Service
public class TenantJobService {

    private static final Set<String> RETRY_FROM = Set.of("FAILED", "DEAD");
    private static final Set<String> CANCEL_FROM = Set.of("READY", "FAILED", "PAUSED", "DEAD");

    public record JobView(UUID id, String queue, String jobType, String state, int attempts,
            @JsonRawValue String progress, String lastError, Instant createdAt, Instant notBefore,
            Instant finishedAt, boolean pausedByTenantState, boolean retryable, boolean cancellable) {
    }

    public record JobList(String tenantState, List<JobView> jobs) {
    }

    private final TenantJobStore store;
    private final SaasMailService mail;
    private final Set<String> retryTypes;
    private final Set<String> cancelTypes;

    public TenantJobService(TenantJobStore store, SaasMailService mail,
            @Value("${yhrm.saas.jobs.tenant-retry:mail.Send}") Set<String> retryTypes,
            @Value("${yhrm.saas.jobs.tenant-cancel:mail.Send}") Set<String> cancelTypes) {
        this.store = store;
        this.mail = mail;
        this.retryTypes = retryTypes;
        this.cancelTypes = cancelTypes;
    }

    @SaasTransactional(readOnly = true)
    public JobList list(String queue, String state, String jobType, Integer limit) {
        int n = limit == null ? 50 : limit;
        if (n < 1 || n > 500) {
            throw ApiException.unprocessable("invalid-limit", "limit is 1..500");
        }
        String tenantState = store.tenantState().orElse(null);
        return new JobList(tenantState, store.list(blank(queue), blank(state), blank(jobType), n).stream()
                .map(j -> view(j, tenantState)).toList());
    }

    @SaasTransactional
    public JobView retry(UUID id) {
        JobRow j = store.find(id, true).orElseThrow(() -> ApiException.notFound("job", id));
        if (!retryTypes.contains(j.jobType())) {
            throw ApiException.conflict("job-not-retryable", j.jobType() + " jobs are retried by the platform only");
        }
        if (!RETRY_FROM.contains(j.state())) {
            throw ApiException.conflict("invalid-job-state", "Only a FAILED or DEAD job can be retried, not "
                    + j.state());
        }
        UUID tenant = TenantContext.current().tenantId();
        store.retry(tenant, id, "retried by user " + TenantContext.current().userAccountId());
        if ("mail.Send".equals(j.jobType())) {
            mail.requeue(id);
        }
        return view(store.find(id, false).orElseThrow(), store.tenantState().orElse(null));
    }

    @SaasTransactional
    public JobView cancel(UUID id) {
        JobRow j = store.find(id, true).orElseThrow(() -> ApiException.notFound("job", id));
        if (!cancelTypes.contains(j.jobType())) {
            throw ApiException.conflict("job-not-cancellable", j.jobType() + " jobs cannot be cancelled");
        }
        if (!CANCEL_FROM.contains(j.state())) {
            throw ApiException.conflict("invalid-job-state", "A " + j.state() + " job cannot be cancelled");
        }
        UUID tenant = TenantContext.current().tenantId();
        store.cancel(tenant, id, "cancelled by user " + TenantContext.current().userAccountId());
        if ("mail.Send".equals(j.jobType())) {
            mail.cancelled(id);
        }
        return view(store.find(id, false).orElseThrow(), store.tenantState().orElse(null));
    }

    private JobView view(JobRow j, String tenantState) {
        return new JobView(j.id(), j.queue(), j.jobType(), j.state(), j.attempts(), j.progress(), j.lastError(),
                j.createdAt(), j.notBefore(), j.finishedAt(),
                "PAUSED".equals(j.state()) && "SUSPENDED".equals(tenantState),
                retryTypes.contains(j.jobType()) && RETRY_FROM.contains(j.state()),
                cancelTypes.contains(j.jobType()) && CANCEL_FROM.contains(j.state()));
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
