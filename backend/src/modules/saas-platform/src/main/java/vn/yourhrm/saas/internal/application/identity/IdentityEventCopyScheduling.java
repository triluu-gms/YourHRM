package vn.yourhrm.saas.internal.application.identity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Copies the identity provider's security events into the tenant audit every
 * {@code yhrm.saas.identity.event-copy.interval} (default 1 min; BR-CORE-091). Part of the SaaS housekeeping, so it
 * runs where {@code yhrm.saas.maintenance.enabled} (off in tests, which call {@link IdentityEventCopyService#copy});
 * {@code yhrm.saas.identity.event-copy.enabled=false} switches it off alone.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = {"yhrm.saas.maintenance.enabled", "yhrm.saas.identity.event-copy.enabled"},
        havingValue = "true", matchIfMissing = true)
class IdentityEventCopyScheduling {

    private static final Logger log = LoggerFactory.getLogger(IdentityEventCopyScheduling.class);

    private final IdentityEventCopyService copy;

    IdentityEventCopyScheduling(IdentityEventCopyService copy) {
        this.copy = copy;
    }

    @Scheduled(fixedDelayString = "${yhrm.saas.identity.event-copy.interval:60s}",
            initialDelayString = "${yhrm.saas.identity.event-copy.interval:60s}")
    void run() {
        try {
            copy.copyAll();
        } catch (RuntimeException e) {
            log.warn("Identity event copy pass failed: {}", e.toString());
        }
    }
}
