package vn.yourhrm.core.internal.application;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Scheduled work of time-bound grants and notification delivery (Dev3 core-p2), next to {@code CoreJobScheduling} and
 * under the same switch {@code yhrm.core.jobs.enabled}: the role-grant expiry at 00:10 Vietnam time (BR-CORE-036,
 * NFR-CORE-015) and the hand-over of due notifications (scheduled sends, end of quiet hours, digests; BR-CORE-073)
 * every minute. Every step is idempotent; the integration tests switch the scheduler off and call the jobs.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.core.jobs.enabled", havingValue = "true")
class AccessConfigJobScheduling {

    private static final Logger log = LoggerFactory.getLogger(AccessConfigJobScheduling.class);
    private static final String ACTOR = "core-access-config-job";

    private final CoreUserLifecycleJob tenants;
    private final RoleGrantExpiryJob expiry;
    private final NotificationService notifications;
    private final BusinessClock clock;

    AccessConfigJobScheduling(CoreUserLifecycleJob tenants, RoleGrantExpiryJob expiry,
            NotificationService notifications, BusinessClock clock) {
        this.tenants = tenants;
        this.expiry = expiry;
        this.notifications = notifications;
        this.clock = clock;
    }

    @Scheduled(cron = "${yhrm.core.jobs.role-grant-expiry-cron:0 10 0 * * *}", zone = "Asia/Ho_Chi_Minh")
    void roleGrantExpiry() {
        for (UUID tenant : tenants.runnableTenants()) {
            inTenant(tenant, () -> expiry.run(clock.today()));
        }
    }

    @Scheduled(cron = "${yhrm.core.jobs.notification-dispatch-cron:0 * * * * *}", zone = "Asia/Ho_Chi_Minh")
    void notificationDispatch() {
        for (UUID tenant : tenants.runnableTenants()) {
            inTenant(tenant, notifications::dispatchDue);
        }
    }

    private static void inTenant(UUID tenantId, Runnable r) {
        try {
            TenantContext.runWith(new TenantContext(tenantId, null, ACTOR, null, null), r);
        } catch (RuntimeException e) {
            log.error("Core access/notification job of tenant {} failed: {}", tenantId, e.toString());
        }
    }
}
