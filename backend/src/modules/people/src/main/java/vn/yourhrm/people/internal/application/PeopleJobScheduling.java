package vn.yourhrm.people.internal.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * People's entry in the job scheduler (ADR-0011), like Core's, T&amp;A's and Payroll's: when
 * {@code yhrm.people.jobs.enabled=true}, the daily run of every tenant at 00:20 Vietnam time (after Core's 00:05 run,
 * before T&amp;A's 01:30 and Payroll's 02:30 runs, which consume People's events), cron overridable. One application
 * instance should enable it; every step is idempotent, so a second instance only repeats work. The integration tests
 * switch it off and call {@link PeopleDailyJob} or the streams' jobs directly.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.people.jobs.enabled", havingValue = "true")
class PeopleJobScheduling {

    private static final Logger log = LoggerFactory.getLogger(PeopleJobScheduling.class);

    private final PeopleDailyJob jobs;
    private final BusinessClock clock;

    PeopleJobScheduling(PeopleDailyJob jobs, BusinessClock clock) {
        this.jobs = jobs;
        this.clock = clock;
        log.info("People job scheduler enabled (activations, due changes, contracts, separations, alerts)");
    }

    @Scheduled(cron = "${yhrm.people.jobs.daily-cron:0 20 0 * * *}", zone = "Asia/Ho_Chi_Minh")
    void daily() {
        jobs.runAllTenants(clock.today());
    }
}
