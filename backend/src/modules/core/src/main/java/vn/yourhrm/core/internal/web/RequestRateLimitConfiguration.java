package vn.yourhrm.core.internal.web;

import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import vn.yourhrm.core.internal.domain.MinuteWindowLimiter;

/** Registers {@link RequestRateLimitInterceptor} on {@code /api/**} (NFR-CORE-014, P2C Dev1). */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "yhrm.core.rate-limit.enabled", havingValue = "true", matchIfMissing = true)
class RequestRateLimitConfiguration implements WebMvcConfigurer {

    private final long perUser;
    private final long perTenant;
    private final MinuteWindowLimiter limiter = new MinuteWindowLimiter(Clock.systemUTC());

    RequestRateLimitConfiguration(@Value("${yhrm.core.rate-limit.per-user-per-minute:1200}") long perUser,
            @Value("${yhrm.core.rate-limit.per-tenant-per-minute:12000}") long perTenant) {
        this.perUser = perUser;
        this.perTenant = perTenant;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new RequestRateLimitInterceptor(limiter, perUser, perTenant)).addPathPatterns("/api/**");
    }
}
