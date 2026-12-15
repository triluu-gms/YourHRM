package vn.yourhrm.saas.internal.application.billing;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Runs {@link BillingJobs#nightly} at {@code yhrm.saas.billing.cron} (VN time, default 02:30). Follows the platform
 * maintenance switch ({@code yhrm.saas.maintenance.enabled}, off in the integration tests, which call the jobs
 * directly). Every step is idempotent: metering replaces a day, an invoice period is drafted once, dunning acts on
 * the step reached, so several instances or a re-run do no harm.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.saas.maintenance.enabled", havingValue = "true", matchIfMissing = true)
class BillingScheduling {

    private final BillingJobs jobs;
    private final BusinessClock clock;

    BillingScheduling(BillingJobs jobs, BusinessClock clock) {
        this.jobs = jobs;
        this.clock = clock;
    }

    @Scheduled(cron = "${yhrm.saas.billing.cron:0 30 2 * * *}", zone = "Asia/Ho_Chi_Minh")
    void nightly() {
        jobs.nightly(clock.today());
    }
}
