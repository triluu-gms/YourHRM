package vn.yourhrm.saas.internal.application.integration;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector.Result;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.integration.IntegrationStore;
import vn.yourhrm.saas.internal.infra.integration.IntegrationStore.Job;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The integration worker (D-dev4-15): executes the {@code integration.Run} jobs of queue {@code integration}, claimed
 * fairly across tenants with {@code saas.claim_jobs}. Per job, in the tenant's context: {@link
 * IntegrationHubService#prepare} (one transaction), the connector call with no transaction held, then {@link
 * IntegrationHubService#complete} (one transaction: outcome, input erased, job finished, alert). A worker that dies in
 * between leaves the run RUNNING and its job is claimed again when its lease expires; connectors key their vendor
 * request on the run id.
 */
@Component
public class IntegrationWorker {

    private static final Logger log = LoggerFactory.getLogger(IntegrationWorker.class);

    private final IntegrationStore store;
    private final IntegrationHubService hub;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final String workerId = "integration-" + UUID.randomUUID().toString().substring(0, 8);

    public IntegrationWorker(IntegrationStore store, IntegrationHubService hub, JsonMapper json,
            @Qualifier(SaasDb.TX) PlatformTransactionManager tm) {
        this.store = store;
        this.hub = hub;
        this.json = json;
        this.tx = new TransactionTemplate(tm);
    }

    /** Claims and executes up to {@code limit} runs; returns how many jobs were claimed. */
    public int runOnce(int limit) {
        List<Job> jobs = call(() -> PlatformContext.call("integration-claim", () -> tx.execute(st -> store.claim(
                workerId, limit, 2))));
        for (Job job : jobs) {
            call(() -> TenantContext.callWith(new TenantContext(job.tenantId(), null, "integration",
                    job.id().toString(), null), () -> {
                        execute(job);
                        return null;
                    }));
        }
        return jobs.size();
    }

    /** Executes until nothing is ready (tests, catching up). */
    public int drain(int limit) {
        int total = 0;
        int n;
        do {
            n = runOnce(limit);
            total += n;
        } while (n > 0);
        return total;
    }

    private void execute(Job job) {
        UUID runId;
        try {
            runId = UUID.fromString(json.readTree(job.payload()).path("run_id").asString());
        } catch (RuntimeException e) {
            tx.executeWithoutResult(st -> store.finishJob(job.tenantId(), job.id(), "DEAD",
                    "malformed integration payload"));
            return;
        }
        IntegrationHubService.Prepared prepared = hub.prepare(runId, job.id()).orElse(null);
        if (prepared == null) {
            return;
        }
        Result result = IntegrationHubService.call(prepared);
        if (!result.ok()) {
            log.info("Integration run {} of tenant {} failed: {}", runId, job.tenantId(), result.error());
        }
        hub.complete(prepared, result);
    }

    private static <T> T call(Callable<T> op) {
        try {
            return op.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The executing loop, with the job runtime ({@code yhrm.bus.enabled}; off in tests: drive the worker). */
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(name = {"yhrm.saas.integrations.enabled", "yhrm.bus.enabled"}, havingValue = "true",
            matchIfMissing = true)
    static class Loop {

        private final IntegrationWorker worker;
        private final int batch;

        Loop(IntegrationWorker worker, @Value("${yhrm.saas.integrations.batch:10}") int batch) {
            this.worker = worker;
            this.batch = batch;
        }

        @Scheduled(fixedDelayString = "${yhrm.saas.integrations.interval:2s}",
                initialDelayString = "${yhrm.bus.initial-delay:10s}")
        void run() {
            try {
                worker.drain(batch);
            } catch (RuntimeException e) {
                log.warn("Integration worker pass failed: {}", e.toString());
            }
        }
    }
}
