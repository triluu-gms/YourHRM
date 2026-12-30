package vn.yourhrm.shared.auth.internal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URL;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import vn.yourhrm.shared.auth.api.PlatformOperator;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;

/**
 * Binds the {@link PlatformOperator} for an operator back-office request ({@code /api/v1/platform/**}). Only a token
 * of the operator realm is accepted: its issuer must be {@code yhrm.platform.jwt.issuer-uri} (the decoder of the
 * platform chain checks the signature against that realm; this filter re-checks the issuer so that no other token can
 * ever pass), and it must carry no tenant claim. Without a configured operator issuer the back-office is closed.
 */
class PlatformOperatorFilter extends OncePerRequestFilter {

    private final String operatorIssuer;

    PlatformOperatorFilter(String operatorIssuer) {
        this.operatorIssuer = operatorIssuer == null || operatorIssuer.isBlank() ? null : operatorIssuer.strip();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken jwtAuth)) {
            chain.doFilter(request, response); // anonymous: the authorization filter answers 401
            return;
        }
        Jwt jwt = jwtAuth.getToken();
        if (operatorIssuer == null) {
            TenantContextFilter.writeProblem(response, "platform-disabled", "The operator back-office is not enabled");
            return;
        }
        URL issuer = jwt.getIssuer();
        if (issuer == null || !operatorIssuer.equals(issuer.toString())) {
            TenantContextFilter.writeProblem(response, "not-an-operator", "Only operator-realm tokens are accepted");
            return;
        }
        if (jwt.hasClaim(TenantContextFilter.TENANT_CLAIM) || jwt.hasClaim(TenantContextFilter.TENANT_CLAIM_ADR)) {
            TenantContextFilter.writeProblem(response, "not-an-operator", "An operator token carries no tenant");
            return;
        }
        Optional<UUID> operatorId = parseUuid(jwt.getSubject());
        if (operatorId.isEmpty() || PlatformOperator.SELF_SERVICE_ID.equals(operatorId.get())) {
            TenantContextFilter.writeProblem(response, "invalid-subject", "The operator subject is not a valid id");
            return;
        }
        String requestId = UUID.randomUUID().toString();
        PlatformOperator operator = new PlatformOperator(operatorId.get(), roles(jwt));
        RequestOrigin origin = new RequestOrigin(RequestOrigin.UI, request.getRemoteAddr(),
                truncate(request.getHeader("User-Agent")), requestId);
        try {
            MDC.put("request_id", requestId);
            response.setHeader("X-Request-Id", requestId);
            PlatformOperator.callWith(operator, () -> RequestOrigin.callWith(origin, () -> {
                chain.doFilter(request, response);
                return null;
            }));
        } catch (IOException | ServletException | RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ServletException(ex);
        } finally {
            MDC.remove("request_id");
        }
    }

    /** Keycloak realm roles ({@code realm_access.roles}). */
    static Set<String> roles(Jwt jwt) {
        Set<String> roles = new LinkedHashSet<>();
        Map<String, Object> realm = jwt.getClaimAsMap("realm_access");
        if (realm != null && realm.get("roles") instanceof Collection<?> c) {
            c.forEach(r -> roles.add(String.valueOf(r)));
        }
        return roles;
    }

    private static String truncate(String s) {
        return s != null && s.length() > 512 ? s.substring(0, 512) : s;
    }

    private static Optional<UUID> parseUuid(String value) {
        try {
            return value == null ? Optional.empty() : Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
