package vn.yourhrm.shared.auth.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.common.entitlement.Entitlements;

/** Enforces {@link Entitled} on tenant endpoints: 403 {@code feature-not-entitled} for a feature not bought. */
final class EntitlementGuard implements HandlerInterceptor {

    private final ObjectProvider<Entitlements> entitlements;

    EntitlementGuard(ObjectProvider<Entitlements> entitlements) {
        this.entitlements = entitlements;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!(handler instanceof HandlerMethod hm)) {
            return true;
        }
        Entitled required = hm.getMethodAnnotation(Entitled.class);
        if (required == null) {
            required = AnnotatedElementUtils.findMergedAnnotation(hm.getBeanType(), Entitled.class);
        }
        if (required == null) {
            return true;
        }
        Entitlements e = entitlements.getIfAvailable();
        if (e == null) {
            return true;
        }
        for (String key : required.value()) {
            if (!e.isEnabled(key, null)) {
                TenantContextFilter.writeProblem(response, "feature-not-entitled",
                        "The subscription of this tenant does not include " + key);
                return false;
            }
        }
        return true;
    }
}
