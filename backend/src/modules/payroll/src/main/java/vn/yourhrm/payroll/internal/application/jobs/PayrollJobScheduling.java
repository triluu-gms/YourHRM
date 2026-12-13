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
 * {@code yhrm.payroll.jobs.enabled=true}, Vietnam time (cron overridable):
 * <ul>
 * <li>the nightly job of every tenant at 02:30 (after T&amp;A's 01:30 run, so its own hold reconciliation is
 * done);</li>
 * <li>the pay-calendar reminders at 07:00;</li>
 * <li>the payslip publication every hour at :05 (BR-PAY-101, {@code PayslipJobs.publishDue});</li>
 * <li>the 183-day residency check on the 1st of each month at 03:30, as of the month just ended (BR-PAY-065,
 * {@code PayrollResidencyJobs.runMonthly}).</li>
 * </ul>
 * One application instance should enable it; the jobs are idempotent, so a second instance only repeats work and adds
 * a report. The integration tests switch it off and call {@link PayrollNightlyJob} / {@link PayrollPeriodicJobs}
 * directly.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.payroll.jobs.enabled", havingValue = "true")
class PayrollJobScheduling {

    private static final Logger log = LoggerFactory.getLogger(PayrollJobScheduling.class);

    private final PayrollNightlyJob jobs;
    private final PayrollPeriodicJobs periodic;
    private final BusinessClock clock;

    PayrollJobScheduling(PayrollNightlyJob jobs, PayrollPeriodicJobs periodic, BusinessClock clock) {
        this.jobs = jobs;
        this.periodic = periodic;
        this.clock = clock;
        log.info("Payroll job scheduler enabled (nightly job, reminders, payslip publication, residency check)");
    }

    @Scheduled(cron = "${yhrm.payroll.jobs.nightly-cron:0 30 2 * * *}", zone = "Asia/Ho_Chi_Minh")
    void nightly() {
        jobs.runAllTenants(clock.today());
    }

    @Scheduled(cron = "${yhrm.payroll.jobs.reminder-cron:0 0 7 * * *}", zone = "Asia/Ho_Chi_Minh")
    void reminders() {
        jobs.remindAllTenants(clock.today());
    }

    @Scheduled(cron = "${yhrm.payroll.jobs.payslip-publish-cron:0 5 * * * *}", zone = "Asia/Ho_Chi_Minh")
    void publishPayslips() {
        periodic.publishPayslipsAllTenants(clock.now());
    }

    @Scheduled(cron = "${yhrm.payroll.jobs.residency-cron:0 30 3 1 * *}", zone = "Asia/Ho_Chi_Minh")
    void residencyCheck() {
        periodic.residencyCheckAllTenants(clock.today());
    }
}
