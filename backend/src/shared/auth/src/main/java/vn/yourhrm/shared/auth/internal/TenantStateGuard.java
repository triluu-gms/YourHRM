package vn.yourhrm.shared.auth.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import vn.yourhrm.shared.auth.api.AllowedWhileSuspended;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantStates;
import vn.yourhrm.shared.common.tenancy.TenantStates.TenantAccess;

/**
 * Enforces the tenant's lifecycle state on every tenant endpoint (BR-SAAS-001, US-SAAS-002): a read-only tenant
 * answers reads and refuses writes with {@code tenant-read-only}; a locked (or terminating) tenant serves only its
 * Tenant Owner, read-only, and refuses everyone else with {@code tenant-locked}; a tenant being provisioned or
 * terminated serves nobody ({@code tenant-unavailable}). Handlers marked {@link AllowedWhileSuspended} (own payslip and
 * PIT certificate, owner export, DSR) stay open while suspended. Without a {@link TenantStates} implementation nothing
 * is restricted.
 */
final class TenantStateGuard implements HandlerInterceptor {

    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS");

    private final ObjectProvider<TenantStates> states;

    TenantStateGuard(ObjectProvider<TenantStates> states) {
        this.states = states;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!(handler instanceof HandlerMethod hm)) {
            return true;
        }
        Optional<TenantContext> ctx = TenantContext.optional();
        TenantStates s = states.getIfAvailable();
        if (ctx.isEmpty() || s == null) {
            return true;
        }
        TenantAccess access = s.of(ctx.get().tenantId());
        String refusal = refusal(access, request.getMethod(), allowListed(hm), ctx.get().identityId());
        if (refusal == null) {
            return true;
        }
        TenantContextFilter.writeProblem(response, refusal, switch (refusal) {
            case "tenant-read-only" -> "The tenant is suspended (read-only): changes are not accepted";
            case "tenant-locked" -> "The tenant is locked: only the Tenant Owner may sign in";
            default -> "The tenant is not available";
        });
        return false;
    }

    /** The problem code that refuses the call, or null when it may proceed. */
    static String refusal(TenantAccess access, String method, boolean allowListed, String identityId) {
        boolean safe = SAFE.contains(method);
        return switch (access.access()) {
            case FULL -> null;
            case READ_ONLY -> safe || allowListed ? null : "tenant-read-only";
            case LOCKED -> {
                if (allowListed) {
                    yield null;
                }
                if (!isOwner(access, identityId)) {
                    yield "tenant-locked";
                }
                yield safe ? null : "tenant-read-only";
            }
            case UNAVAILABLE -> "tenant-unavailable";
        };
    }

    private static boolean isOwner(TenantAccess access, String identityId) {
        return access.ownerIdentityId() != null && identityId != null
                && access.ownerIdentityId().toString().equalsIgnoreCase(identityId);
    }

    private static boolean allowListed(HandlerMethod hm) {
        return hm.hasMethodAnnotation(AllowedWhileSuspended.class)
                || AnnotatedElementUtils.hasAnnotation(hm.getBeanType(), AllowedWhileSuspended.class);
    }
}
