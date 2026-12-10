package vn.yourhrm.core.internal.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Core's entry in the job scheduler (ADR-0011), like T&amp;A's and Payroll's: when {@code yhrm.core.jobs.enabled=true},
 * the daily user-lifecycle / effective-date run of every tenant at 00:05 Vietnam time and the due access revocations
 * every 15 minutes (cron overridable). One application instance should enable it; every step is idempotent, so a
 * second instance only repeats work. The integration tests switch it off and call {@link CoreUserLifecycleJob}.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.core.jobs.enabled", havingValue = "true")
class CoreJobScheduling {

    private static final Logger log = LoggerFactory.getLogger(CoreJobScheduling.class);

    private final CoreUserLifecycleJob jobs;
    private final BusinessClock clock;

    CoreJobScheduling(CoreUserLifecycleJob jobs, BusinessClock clock) {
        this.jobs = jobs;
        this.clock = clock;
        log.info("Core job scheduler enabled (user lifecycle and effective-date events)");
    }

    @Scheduled(cron = "${yhrm.core.jobs.daily-cron:0 5 0 * * *}", zone = "Asia/Ho_Chi_Minh")
    void daily() {
        jobs.runAllTenants(clock.today());
    }

    @Scheduled(cron = "${yhrm.core.jobs.revocation-cron:0 */15 * * * *}", zone = "Asia/Ho_Chi_Minh")
    void revocations() {
        jobs.revocationsAllTenants();
    }
}
