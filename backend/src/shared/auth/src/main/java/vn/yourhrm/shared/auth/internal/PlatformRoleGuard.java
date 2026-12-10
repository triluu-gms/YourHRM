package vn.yourhrm.shared.auth.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import vn.yourhrm.shared.auth.api.PlatformOperator;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/**
 * Enforces {@link RequiresPlatformRole} on {@code /api/v1/platform/**}: a handler without it is refused (fail closed,
 * like {@link EndpointDeclarationGuard} for tenant endpoints), and the signed-in operator needs one of its roles.
 */
final class PlatformRoleGuard implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod hm)) {
            return true;
        }
        RequiresPlatformRole required = hm.getMethodAnnotation(RequiresPlatformRole.class);
        if (required == null) {
            throw new AccessDeniedException("Platform endpoint declares no platform role (@RequiresPlatformRole)");
        }
        PlatformOperator operator = PlatformOperator.optional()
                .orElseThrow(() -> new AccessDeniedException("No platform operator is signed in"));
        if (!operator.hasAnyRole(required.value())) {
            throw new AccessDeniedException("The operator holds none of the platform roles this action needs");
        }
        return true;
    }
}
