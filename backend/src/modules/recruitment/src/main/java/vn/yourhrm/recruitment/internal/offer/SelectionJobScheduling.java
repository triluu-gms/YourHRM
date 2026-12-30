package vn.yourhrm.recruitment.internal.offer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Schedules {@link SelectionJobRunner} when {@code yhrm.recruitment.jobs.enabled=true} (off by default and in the
 * tests, which call the runner): reminders and scorecard chasing every 15 minutes, expiry daily at 00:05 Vietnam time
 * (crons overridable). One application instance should enable it; the runs are idempotent.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.recruitment.jobs.enabled", havingValue = "true")
class SelectionJobScheduling {

    private static final Logger log = LoggerFactory.getLogger(SelectionJobScheduling.class);

    private final SelectionJobRunner runner;
    private final BusinessClock clock;

    SelectionJobScheduling(SelectionJobRunner runner, BusinessClock clock) {
        this.runner = runner;
        this.clock = clock;
        log.info("Recruitment selection job scheduler enabled (interview reminders, scorecard chase, expiry)");
    }

    @Scheduled(cron = "${yhrm.recruitment.jobs.selection-cron:0 */15 * * * *}", zone = "Asia/Ho_Chi_Minh")
    void frequent() {
        runner.runFrequent(clock.now());
    }

    @Scheduled(cron = "${yhrm.recruitment.jobs.expiry-cron:0 5 0 * * *}", zone = "Asia/Ho_Chi_Minh")
    void daily() {
        runner.runDaily(clock.today(), clock.now());
    }
}
