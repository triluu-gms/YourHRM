package vn.yourhrm.saas.internal.web.integration;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.web.filter.OncePerRequestFilter;
import vn.yourhrm.saas.internal.application.integration.ApiCaller;
import vn.yourhrm.saas.internal.application.integration.ApiRateLimiter;
import vn.yourhrm.saas.internal.application.integration.ApiRateLimiter.Decision;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Binds the context of a public API request (BR-SAAS-055..057), right after Spring Security has authenticated the
 * bearer credential through {@link ApiCredentialIntrospector} (an API key or an access token of the client-credentials
 * grant). The tenant comes only from that verified credential, as it comes only from the validated JWT on the tenant
 * API (ADR-0003); no header is read here.
 *
 * <ol>
 * <li>Rate limits ({@link ApiRateLimiter}): 429 problem with {@code Retry-After}; {@code X-RateLimit-Limit} /
 * {@code X-RateLimit-Remaining} on every answer.</li>
 * <li>The request runs with {@link TenantContext} (no user; identity {@code api:<clientId>}), {@link RequestOrigin}
 * channel API and the {@link ApiCaller} bound.</li>
 * </ol>
 */
final class PublicApiFilter extends OncePerRequestFilter {

    /** Served without a credential. */
    static final java.util.Set<String> OPEN_PATHS = java.util.Set.of("/api/public/v1/openapi.json",
            "/api/public/oauth/token");

    private final ApiRateLimiter limiter;

    PublicApiFilter(ApiRateLimiter limiter) {
        this.limiter = limiter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (OPEN_PATHS.contains(path)) {
            chain.doFilter(request, response);
            return;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof OAuth2AuthenticatedPrincipal p)
                || !(p.getAttribute(ApiCredentialIntrospector.CALLER) instanceof ApiCaller c)) {
            // any other authentication (e.g. a tenant user's JWT) is no API client credential
            response.setHeader("WWW-Authenticate", "Bearer realm=\"yourhrm-public-api\"");
            problem(response, 401, "unauthenticated", "Unauthorized", "A valid API key or access token is required");
            return;
        }
        String requestId = UUID.randomUUID().toString();
        TenantContext ctx = new TenantContext(c.tenantId(), null, "api:" + c.clientId(), requestId, null);
        RequestOrigin origin = new RequestOrigin(RequestOrigin.API, request.getRemoteAddr(), null, requestId);
        MDC.put("tenant_id", c.tenantId().toString());
        MDC.put("request_id", requestId);
        response.setHeader("X-Request-Id", requestId);
        try {
            TenantContext.callWith(ctx, () -> RequestOrigin.callWith(origin, () -> ApiCaller.callWith(c, () -> {
                handle(c, request, response, chain);
                return null;
            })));
        } catch (IOException | ServletException | RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ServletException(ex);
        } finally {
            MDC.remove("tenant_id");
            MDC.remove("request_id");
        }
    }

    private void handle(ApiCaller c, HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        Decision d = limiter.acquire(c);
        if (d.limitValue() > 0 && d.limitValue() < Long.MAX_VALUE) {
            response.setHeader("X-RateLimit-Limit", String.valueOf(d.limitValue()));
            response.setHeader("X-RateLimit-Remaining", String.valueOf(d.remaining()));
        }
        if (!d.allowed()) {
            response.setHeader("Retry-After", String.valueOf(d.retryAfterSeconds()));
            problem(response, 429, "rate-limited", "Too Many Requests",
                    "Rate limit " + d.limit() + " (" + d.limitValue() + ") reached; retry after "
                            + d.retryAfterSeconds() + " s");
            return;
        }
        chain.doFilter(request, response);
        if (response.getStatus() >= 400) {
            limiter.error(c);
        }
    }

    static void problem(HttpServletResponse response, int status, String code, String title, String detail)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"type\":\"urn:yourhrm:problem:" + code + "\",\"title\":\"" + title
                + "\",\"status\":" + status + ",\"detail\":\"" + detail.replace("\"", "'") + "\",\"code\":\"" + code
                + "\"}");
    }
}
