package vn.yourhrm.saas.internal.application.lifecycle;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs {@link LifecycleJobs} every {@code yhrm.saas.lifecycle.interval} (default 1 minute). On when
 * {@code yhrm.saas.lifecycle.enabled} is true (application.yml); the integration tests switch it off and call the
 * jobs directly. Safe on several instances: exports are claimed with SKIP LOCKED, report jobs through
 * {@code saas.claim_jobs}, and the purge batches are idempotent.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.saas.lifecycle.enabled", havingValue = "true")
class LifecycleScheduling {

    private final LifecycleJobs jobs;

    LifecycleScheduling(LifecycleJobs jobs) {
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${yhrm.saas.lifecycle.interval:60s}", initialDelayString = "60s")
    void tick() {
        jobs.runAll();
    }
}
