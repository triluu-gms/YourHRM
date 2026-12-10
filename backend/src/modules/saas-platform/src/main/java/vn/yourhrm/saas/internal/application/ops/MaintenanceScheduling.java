package vn.yourhrm.saas.internal.application.ops;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs {@link PlatformMaintenance} nightly ({@code yhrm.saas.maintenance.cron}, VN time) and once at start-up, so an
 * instance that was down for days never inserts into a missing partition. On by default
 * ({@code yhrm.saas.maintenance.enabled}); the integration tests switch it off and call it directly. Safe on several
 * instances: the database functions serialise on advisory locks and skip what exists.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.saas.maintenance.enabled", havingValue = "true", matchIfMissing = true)
class MaintenanceScheduling {

    private final PlatformMaintenance maintenance;

    MaintenanceScheduling(PlatformMaintenance maintenance) {
        this.maintenance = maintenance;
    }

    @EventListener(ApplicationReadyEvent.class)
    void atStartup() {
        maintenance.run();
    }

    @Scheduled(cron = "${yhrm.saas.maintenance.cron:0 15 1 * * *}", zone = "Asia/Ho_Chi_Minh")
    void nightly() {
        maintenance.run();
    }
}
