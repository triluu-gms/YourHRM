package vn.yourhrm.core.internal.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import vn.yourhrm.core.internal.domain.MinuteWindowLimiter;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Request rate limits of the tenant API (NFR-CORE-014, P2C Dev1): per signed-in user and per tenant, in fixed
 * one-minute windows ({@code yhrm.core.rate-limit.per-user-per-minute}, default 1200, and
 * {@code ...per-tenant-per-minute}, default 12000; {@code yhrm.core.rate-limit.enabled=false} switches it off). A call
 * over a limit gets 429 {@code rate-limited} with {@code Retry-After}. The public API of API clients has its own,
 * stricter limits in SaaS (BR-SAAS-057); sign-in brute force is Keycloak's (ADR-0005). Requests without a tenant
 * (public endpoints, operators) are not counted here.
 */
public class RequestRateLimitInterceptor implements HandlerInterceptor {

    private final MinuteWindowLimiter limiter;
    private final long perUser;
    private final long perTenant;

    public RequestRateLimitInterceptor(MinuteWindowLimiter limiter, long perUser, long perTenant) {
        this.limiter = limiter;
        this.perUser = perUser;
        this.perTenant = perTenant;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!(handler instanceof HandlerMethod)) {
            return true;
        }
        Optional<TenantContext> ctx = TenantContext.optional();
        if (ctx.isEmpty() || ctx.get().tenantId() == null) {
            return true;
        }
        TenantContext c = ctx.get();
        String who = c.userAccountId() != null ? c.userAccountId().toString() : c.identityId();
        MinuteWindowLimiter.Decision user = who == null ? null
                : limiter.tryAcquire("u:" + c.tenantId() + ":" + who, perUser);
        if (user != null && !user.allowed()) {
            return refuse(response, user, "user", perUser);
        }
        MinuteWindowLimiter.Decision tenant = limiter.tryAcquire("t:" + c.tenantId(), perTenant);
        if (!tenant.allowed()) {
            return refuse(response, tenant, "tenant", perTenant);
        }
        response.setHeader("X-RateLimit-Remaining", String.valueOf(user == null ? tenant.remaining()
                : Math.min(user.remaining(), tenant.remaining())));
        return true;
    }

    private static boolean refuse(HttpServletResponse response, MinuteWindowLimiter.Decision d, String scope,
            long limit) throws IOException {
        response.setStatus(429);
        response.setHeader("Retry-After", String.valueOf(d.retryAfterSeconds()));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("""
                {"type":"about:blank","title":"Too Many Requests","status":429,"code":"rate-limited",\
                "detail":"Too many requests per minute for this %s, try again in %d s","limit":%d,"scope":"%s"}"""
                .formatted(scope, d.retryAfterSeconds(), limit, scope));
        return false;
    }
}
