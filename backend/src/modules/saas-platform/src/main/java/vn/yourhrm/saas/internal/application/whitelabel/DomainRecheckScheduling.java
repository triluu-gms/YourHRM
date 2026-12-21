package vn.yourhrm.saas.internal.application.whitelabel;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Nightly re-check of sender domains and custom host names ({@code yhrm.saas.white-label.recheck.cron}, VN time; off
 * with {@code yhrm.saas.white-label.recheck.enabled=false}). Idempotent, so several instances only repeat work.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.saas.white-label.recheck.enabled", havingValue = "true", matchIfMissing = true)
class DomainRecheckScheduling {

    private final DomainRecheckService service;

    DomainRecheckScheduling(DomainRecheckService service) {
        this.service = service;
    }

    @Scheduled(cron = "${yhrm.saas.white-label.recheck.cron:0 20 3 * * *}", zone = "Asia/Ho_Chi_Minh")
    void nightly() throws Exception {
        PlatformContext.call("DOMAIN_RECHECK", service::recheck);
    }
}
