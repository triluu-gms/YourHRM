package vn.yourhrm.saas.internal.application.identity;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Runs {@link DedicatedRealmSyncService#sync} nightly ({@code yhrm.saas.identity.realm-sync.cron}, VN time), after
 * the release window in which the shared realm is reconfigured. On by default
 * ({@code yhrm.saas.identity.realm-sync.enabled}); safe on several instances (advisory lock per realm).
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.saas.identity.realm-sync.enabled", havingValue = "true", matchIfMissing = true)
class DedicatedRealmSyncScheduling {

    static final String PURPOSE = "IDENTITY_REALM_SYNC";

    private final DedicatedRealmSyncService service;

    DedicatedRealmSyncScheduling(DedicatedRealmSyncService service) {
        this.service = service;
    }

    @Scheduled(cron = "${yhrm.saas.identity.realm-sync.cron:0 45 2 * * *}", zone = "Asia/Ho_Chi_Minh")
    void nightly() throws Exception {
        PlatformContext.call(PURPOSE, () -> service.sync(null, false));
    }
}
