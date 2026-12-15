package vn.yourhrm.saas.internal.application.support;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Ends support grants automatically (US-SAAS-016): every {@code yhrm.saas.support.expiry-interval} (default 1 min)
 * expired windows are closed with their session summary. Part of the SaaS housekeeping, so it runs where
 * {@code yhrm.saas.maintenance.enabled} (off in tests, which call {@link SupportGrantService#expireDue} directly).
 * Core refuses an expired grant on its own (window check), so a late run never extends access.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.saas.maintenance.enabled", havingValue = "true", matchIfMissing = true)
class SupportGrantScheduling {

    private final SupportGrantService grants;
    private final BreakGlassService breakGlass;

    SupportGrantScheduling(SupportGrantService grants, BreakGlassService breakGlass) {
        this.grants = grants;
        this.breakGlass = breakGlass;
    }

    @Scheduled(fixedDelayString = "${yhrm.saas.support.expiry-interval:60s}",
            initialDelayString = "${yhrm.saas.support.expiry-interval:60s}")
    void expire() {
        grants.expireDue();
        breakGlass.expireDue();
        breakGlass.alertOverdue();
    }
}
