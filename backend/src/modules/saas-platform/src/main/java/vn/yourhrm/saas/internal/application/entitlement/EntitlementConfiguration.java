package vn.yourhrm.saas.internal.application.entitlement;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.entitlement.TenantLimits;

/**
 * Registers the database-backed {@link TenantLimits} and {@link Entitlements}. {@code yhrm.saas.entitlements.enabled=false} leaves it out so
 * the integration tests' {@code TestTenantLimits} can set limits per tenant without a subscription (and nothing
 * is gated by {@code @Entitled}).
 */
@Configuration(proxyBeanMethods = false)
class EntitlementConfiguration {

    @Bean
    @ConditionalOnProperty(name = "yhrm.saas.entitlements.enabled", havingValue = "true", matchIfMissing = true)
    TenantLimits saasTenantLimits(EntitlementService entitlements,
            vn.yourhrm.saas.internal.application.ops.QuotaService quotas) {
        return new SaasTenantLimits(entitlements, quotas);
    }

    @Bean
    @ConditionalOnProperty(name = "yhrm.saas.entitlements.enabled", havingValue = "true", matchIfMissing = true)
    Entitlements saasEntitlements(EntitlementService entitlements) {
        return new SaasEntitlements(entitlements);
    }
}
