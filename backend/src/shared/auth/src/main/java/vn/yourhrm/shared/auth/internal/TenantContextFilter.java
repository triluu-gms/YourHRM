package vn.yourhrm.shared.auth.internal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import vn.yourhrm.shared.auth.api.spi.SupportAccessRefused;
import vn.yourhrm.shared.auth.api.spi.UserAccountResolver;
import vn.yourhrm.shared.auth.api.spi.UserAccountResolver.ResolvedUser;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;
import vn.yourhrm.shared.common.tenancy.SupportSession;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantRealms;

/**
 * Binds the {@link TenantContext} for an authenticated request (ADR-0003 decision 1-2, US-CORE-041).
 *
 * <p>Runs right after bearer-token authentication. The tenant comes ONLY from the validated JWT
 * (claim {@code tenant_id}, falling back to {@code tid} as named in ADR-0003/0005) and the identity from
 * {@code sub}; request headers and bodies are never consulted for them. The identity is mapped to the
 * tenant user account through Core ({@link UserAccountResolver}); unknown or deactivated users get 403.
 * The rest of the filter chain and the handler run inside the {@link ScopedValue} binding, together with the
 * {@link RequestOrigin} of the request for the audit trail (BR-CORE-090: client address, user agent, correlation id).
 *
 * <p>Realm check (SP-8 decision c): a DEDICATED tenant signs in through its own Keycloak realm. A user token is accepted
 * only when its issuer is the realm of the tenant it names ({@link TenantRealms}): the tenant's own realm for a
 * dedicated tenant, never a dedicated realm ({@code yhrm-t-*}) for any other tenant. So a token minted by one tenant's
 * realm can never act for another tenant, whatever its {@code tenant_id} claim says.
 */
public class TenantContextFilter extends OncePerRequestFilter {

    public static final String TENANT_CLAIM = "tenant_id";
    public static final String TENANT_CLAIM_ADR = "tid";
    /** Claims of a platform support operator token (BR-CORE-041). */
    public static final String OPERATOR_CLAIM = "operator_id";
    public static final String SUPPORT_GRANT_CLAIM = "support_grant_id";
    /** Response header of every request of a support session (the client shows a persistent banner from it). */
    public static final String SUPPORT_SESSION_HEADER = "X-Support-Session";
    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final int MAX_USER_AGENT = 512;
    private static final Logger log = LoggerFactory.getLogger(TenantContextFilter.class);

    /** Realm-name prefix of a dedicated tenant (SP-8 decision c). */
    public static final String DEDICATED_REALM_PREFIX = "yhrm-t-";

    private final UserAccountResolver userAccountResolver;
    private final Supplier<TenantRealms> realms;

    public TenantContextFilter(UserAccountResolver userAccountResolver) {
        this(userAccountResolver, () -> null);
    }

    /** {@code realms} may supply null (no SaaS module): then no tenant has a dedicated realm. */
    public TenantContextFilter(UserAccountResolver userAccountResolver, Supplier<TenantRealms> realms) {
        this.userAccountResolver = userAccountResolver;
        this.realms = realms;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken jwtAuth)) {
            chain.doFilter(request, response); // anonymous: the authorization filter answers 401 where needed
            return;
        }
        Jwt jwt = jwtAuth.getToken();
        Optional<UUID> tenantId = parseUuid(Optional.ofNullable(jwt.getClaimAsString(TENANT_CLAIM))
                .orElse(jwt.getClaimAsString(TENANT_CLAIM_ADR)));
        if (tenantId.isEmpty()) {
            writeProblem(response, "no-tenant", "The access token carries no valid tenant claim");
            return;
        }
        if (jwt.hasClaim(OPERATOR_CLAIM) || jwt.hasClaim(SUPPORT_GRANT_CLAIM)) {
            supportSession(request, response, chain, jwt, tenantId.get());
            return;
        }
        if (!issuedByTenantRealm(jwt, tenantId.get())) {
            writeProblem(response, "wrong-realm", "The access token was not issued by the tenant's identity realm");
            return;
        }
        Optional<UUID> identityId = parseUuid(jwt.getSubject());
        if (identityId.isEmpty()) {
            writeProblem(response, "invalid-subject", "The access token subject is not a valid identity id");
            return;
        }
        String requestId = requestId(request);

        TenantContext provisional = new TenantContext(tenantId.get(), null, jwt.getSubject(), requestId, null);
        try {
            Optional<ResolvedUser> user = TenantContext.callWith(provisional,
                    () -> userAccountResolver.resolve(tenantId.get(), identityId.get()));
            if (user.isEmpty()) {
                writeProblem(response, "unknown-user", "No user account of this tenant is linked to the identity");
                return;
            }
            if (!user.get().mayAccess()) {
                writeProblem(response, "user-inactive", "The user account is not active");
                return;
            }
            TenantContext ctx = provisional.withUser(user.get().userAccountId(), user.get().locale());
            MDC.put("tenant_id", ctx.tenantId().toString());
            MDC.put("request_id", requestId);
            response.setHeader("X-Request-Id", requestId);
            RequestOrigin origin = origin(request, requestId);
            TenantContext.callWith(ctx, () -> RequestOrigin.callWith(origin, () -> {
                chain.doFilter(request, response);
                return null;
            }));
        } catch (IOException | ServletException | RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ServletException(ex);
        } finally {
            MDC.remove("tenant_id");
            MDC.remove("request_id");
        }
    }

    /**
     * A platform operator acting under a tenant-approved support grant (BR-CORE-041): no tenant user account; Core
     * validates the grant and logs the request (refusals too) before anything else runs.
     */
    private void supportSession(HttpServletRequest request, HttpServletResponse response, FilterChain chain, Jwt jwt,
            UUID tenantId) throws IOException, ServletException {
        Optional<UUID> operatorId = parseUuid(jwt.getClaimAsString(OPERATOR_CLAIM));
        Optional<UUID> grantId = parseUuid(jwt.getClaimAsString(SUPPORT_GRANT_CLAIM));
        String requestId = requestId(request);
        TenantContext ctx = new TenantContext(tenantId, null, jwt.getSubject(), requestId, null);
        RequestOrigin origin = origin(request, requestId);
        try {
            // the origin is bound already while the grant is checked, so the access is logged with the client address
            Optional<SupportSession> session;
            try {
                session = operatorId.isEmpty() || grantId.isEmpty() ? Optional.empty()
                        : TenantContext.callWith(ctx, () -> RequestOrigin.callWith(origin,
                                () -> userAccountResolver.resolveSupport(tenantId, operatorId.get(), grantId.get(),
                                        request.getMethod(), request.getRequestURI())));
            } catch (SupportAccessRefused refused) {
                writeProblem(response, refused.code(), refused.getMessage());
                return;
            }
            if (session.isEmpty()) {
                writeProblem(response, "support-grant-invalid",
                        "No valid, tenant-approved support grant covers this operator access");
                return;
            }
            MDC.put("tenant_id", tenantId.toString());
            MDC.put("request_id", requestId);
            response.setHeader("X-Request-Id", requestId);
            // what the persistent support banner shows (US-SAAS-017): grant, mode, masking, end of the window
            SupportSession s = session.get();
            response.setHeader(SUPPORT_SESSION_HEADER, "grant=" + s.supportGrantId() + "; mode="
                    + (s.readWrite() ? "READ_WRITE" : "READ") + "; masked=" + !s.includesSensitive() + "; expires="
                    + s.validTo() + (s.impersonating() ? "; impersonating=" + s.impersonatedUserId() : ""));
            // "view as user" (BR-SAAS-035): the request runs as that user AND the operator (both in the audit)
            TenantContext acting = s.impersonating() ? ctx.withUser(s.impersonatedUserId(), null) : ctx;
            TenantContext.callWith(acting, () -> SupportSession.callWith(session.get(), () -> RequestOrigin.callWith(
                    origin, () -> {
                        chain.doFilter(request, response);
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

    /**
     * True when the token's issuer is the realm the tenant signs in through: its dedicated realm when it has one,
     * otherwise any realm that is not a dedicated one. A token without issuer (tests) counts as the shared realm.
     */
    boolean issuedByTenantRealm(Jwt jwt, UUID tenantId) {
        String issuerRealm = realmOf(jwt.getClaimAsString("iss"));
        TenantRealms r = realms.get();
        Optional<String> dedicated = r == null ? Optional.empty() : r.dedicatedRealm(tenantId);
        if (dedicated.isPresent()) {
            return dedicated.get().equals(issuerRealm);
        }
        return issuerRealm == null || !issuerRealm.startsWith(DEDICATED_REALM_PREFIX);
    }

    /** {@code https://host/realms/<realm>} → {@code <realm>}; null when the issuer names no realm. */
    static String realmOf(String issuer) {
        if (issuer == null) {
            return null;
        }
        int i = issuer.lastIndexOf("/realms/");
        if (i < 0) {
            return null;
        }
        String realm = issuer.substring(i + "/realms/".length());
        return realm.endsWith("/") ? realm.substring(0, realm.length() - 1) : realm;
    }

    private static String requestId(HttpServletRequest request) {
        return Optional.ofNullable(request.getHeader("X-Request-Id"))
                .filter(h -> SAFE_REQUEST_ID.matcher(h).matches())
                .orElseGet(() -> UUID.randomUUID().toString());
    }

    /**
     * Interactive users sign in through the web / mobile UI; machine API clients (client-credentials tokens) are a
     * Phase 2 SaaS feature, so every request accepted here is channel UI. The correlation id of a call chain comes
     * from {@code X-Correlation-Id} when it is well-formed, otherwise it is the request id.
     */
    private static RequestOrigin origin(HttpServletRequest request, String requestId) {
        String userAgent = request.getHeader("User-Agent");
        if (userAgent != null && userAgent.length() > MAX_USER_AGENT) {
            userAgent = userAgent.substring(0, MAX_USER_AGENT);
        }
        String correlationId = Optional.ofNullable(request.getHeader("X-Correlation-Id"))
                .filter(h -> SAFE_REQUEST_ID.matcher(h).matches()).orElse(requestId);
        return new RequestOrigin(RequestOrigin.UI, request.getRemoteAddr(), userAgent, correlationId);
    }

    private static Optional<UUID> parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    static void writeProblem(HttpServletResponse response, String code, String detail) throws IOException {
        log.debug("Request rejected: {} ({})", code, detail);
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"type\":\"urn:yourhrm:problem:" + code + "\",\"title\":\"Forbidden\","
                + "\"status\":403,\"detail\":\"" + detail + "\",\"code\":\"" + code + "\"}");
    }
}
