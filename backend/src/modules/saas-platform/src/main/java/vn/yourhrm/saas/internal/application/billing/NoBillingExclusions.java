package vn.yourhrm.saas.internal.application.billing;

import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The default {@link BillingExclusions}: every tenant is billed, until a real implementation is present (D-dev2-20). */
public final class NoBillingExclusions implements BillingExclusions {

    @Override
    public boolean excluded(UUID tenantId) {
        return false;
    }

    @Configuration(proxyBeanMethods = false)
    static class Defaults {

        @Bean
        @ConditionalOnMissingBean(BillingExclusions.class)
        BillingExclusions noBillingExclusions() {
            return new NoBillingExclusions();
        }
    }
}
