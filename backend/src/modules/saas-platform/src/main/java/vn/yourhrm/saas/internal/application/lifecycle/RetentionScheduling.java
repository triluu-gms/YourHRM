package vn.yourhrm.saas.internal.application.lifecycle;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs the retention job for every live tenant nightly ({@code yhrm.saas.lifecycle.retention-cron}, VN time): a dry
 * run until {@code yhrm.saas.lifecycle.retention-apply} is switched on (BR-SAAS-082).
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.saas.lifecycle.enabled", havingValue = "true")
class RetentionScheduling {

    private final RetentionJobService retention;

    RetentionScheduling(RetentionJobService retention) {
        this.retention = retention;
    }

    @Scheduled(cron = "${yhrm.saas.lifecycle.retention-cron:0 30 2 * * *}", zone = "Asia/Ho_Chi_Minh")
    void nightly() {
        retention.runAllTenants();
    }
}
