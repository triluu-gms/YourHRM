package vn.yourhrm.shared.auth.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.spi.SupportGrants;
import vn.yourhrm.shared.common.tenancy.SupportSession;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Enforces {@link BlockedDuringImpersonation} (D-dev3-13): an impersonating support session calling an annotated
 * handler gets 403 {@code blocked-during-impersonation}; the attempt goes to the tenant's operator access log through
 * {@link SupportGrants#recordAccess} with the refusal. Other requests pass.
 */
final class ImpersonationBlockGuard implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(ImpersonationBlockGuard.class);

    private final ObjectProvider<SupportGrants> grants;

    ImpersonationBlockGuard(ObjectProvider<SupportGrants> grants) {
        this.grants = grants;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!(handler instanceof HandlerMethod hm)) {
            return true;
        }
        Optional<SupportSession> session = SupportSession.optional().filter(SupportSession::impersonating);
        if (session.isEmpty()) {
            return true;
        }
        BlockedDuringImpersonation blocked = blocked(hm);
        if (blocked == null) {
            return true;
        }
        String refusal = "BLOCKED:" + blocked.value();
        SupportSession s = session.get();
        log.warn("Operator {} refused {} {} while impersonating ({})", s.operatorId(), request.getMethod(),
                request.getRequestURI(), refusal);
        SupportGrants registry = grants.getIfAvailable();
        if (registry != null) {
            try {
                TenantContext.optional().flatMap(c -> registry.find(c.tenantId(), s.supportGrantId()))
                        .ifPresent(g -> registry.recordAccess(g, new SupportGrants.Access(request.getMethod(),
                                request.getRequestURI(), null, refusal)));
            } catch (RuntimeException e) {
                log.error("The refused impersonation attempt could not be logged: {}", e.toString());
            }
        }
        TenantContextFilter.writeProblem(response, "blocked-during-impersonation",
                "This action is not allowed while viewing as a user (" + blocked.value() + ")");
        return false;
    }

    static BlockedDuringImpersonation blocked(HandlerMethod hm) {
        BlockedDuringImpersonation m = AnnotatedElementUtils.findMergedAnnotation(hm.getMethod(),
                BlockedDuringImpersonation.class);
        return m != null ? m
                : AnnotatedElementUtils.findMergedAnnotation(hm.getBeanType(), BlockedDuringImpersonation.class);
    }
}
