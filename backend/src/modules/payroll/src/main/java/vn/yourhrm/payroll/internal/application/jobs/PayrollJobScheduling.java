package vn.yourhrm.payroll.internal.application.jobs;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Payroll's stand-in for the platform job scheduler (SaaS, not built yet), like T&amp;A's: when
 * {@code yhrm.payroll.jobs.enabled=true}, the nightly job of every tenant at 02:30 (after T&amp;A's 01:30 run, so its
 * own hold reconciliation is done) and the pay-calendar reminders at 07:00, Vietnam time (cron overridable). One
 * application instance should enable it; the steps are idempotent, so a second instance only repeats work and adds a
 * report. The integration tests switch it off and call {@link PayrollNightlyJob} directly.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.payroll.jobs.enabled", havingValue = "true")
class PayrollJobScheduling {

    private static final Logger log = LoggerFactory.getLogger(PayrollJobScheduling.class);

    private final PayrollNightlyJob jobs;
    private final BusinessClock clock;

    PayrollJobScheduling(PayrollNightlyJob jobs, BusinessClock clock) {
        this.jobs = jobs;
        this.clock = clock;
        log.info("Payroll job scheduler enabled (nightly job and reminders)");
    }

    @Scheduled(cron = "${yhrm.payroll.jobs.nightly-cron:0 30 2 * * *}", zone = "Asia/Ho_Chi_Minh")
    void nightly() {
        jobs.runAllTenants(clock.today());
    }

    @Scheduled(cron = "${yhrm.payroll.jobs.reminder-cron:0 0 7 * * *}", zone = "Asia/Ho_Chi_Minh")
    void reminders() {
        jobs.remindAllTenants(clock.today());
    }
}
