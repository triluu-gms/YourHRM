package vn.yourhrm.shared.auth.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.common.entitlement.Entitlements;

/**
 * Enforces {@link Entitled} on tenant endpoints (BR-SAAS-008): 403 {@code feature-not-entitled} for a feature not
 * bought; for a feature whose subscription ended, reads pass and changes get 403 {@code feature-read-only}
 * (US-SAAS-007). Checked for every legal entity the request names ({@link Entitled#legalEntityParam()} as path
 * variable or query parameter), else for the tenant. A method-level {@link Entitled} or {@link Baseline} replaces
 * the class-level declaration.
 */
final class EntitlementGuard implements HandlerInterceptor {

    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS");

    private final ObjectProvider<Entitlements> entitlements;
    private final ObjectProvider<EntitlementCheck> check;

    EntitlementGuard(ObjectProvider<Entitlements> entitlements, ObjectProvider<EntitlementCheck> check) {
        this.entitlements = entitlements;
        this.check = check;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!(handler instanceof HandlerMethod hm)) {
            return true;
        }
        Entitled required = required(hm);
        if (required == null) {
            return true;
        }
        Entitlements e = entitlements.getIfAvailable();
        if (e == null) {
            return true;
        }
        boolean read = SAFE.contains(request.getMethod());
        List<UUID> legalEntities = legalEntities(request, required);
        for (String key : required.value()) {
            for (UUID le : legalEntities) {
                String[] problem = EntitlementCheck.problem(e.access(key, le), read, key, le);
                if (problem != null) {
                    TenantContextFilter.writeProblem(response, problem[0], problem[1]);
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * The legal entities the request is about: the {@link Entitled#legalEntityOf()} record's when its id is in the
     * path (a record not found is left to the handler, 404), else the {@link Entitled#legalEntityParam()} path
     * variable, else that query parameter (every value when repeated or comma-separated); a list holding only null
     * when it names none. A value that is not a UUID is left to the handler (400) and checked as tenant-wide here.
     */
    List<UUID> legalEntities(HttpServletRequest request, Entitled required) {
        Object vars = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (!required.legalEntityOf().isEmpty() && vars instanceof Map<?, ?> m
                && m.get(required.recordParam()) instanceof String v) {
            List<UUID> ids = new ArrayList<>();
            ids.add(uuid(v) == null ? null
                    : check.getObject().legalEntityOf(required.legalEntityOf(), uuid(v)).orElse(null));
            return ids;
        }
        return named(request, vars, required.legalEntityParam());
    }

    static List<UUID> named(HttpServletRequest request, Object vars, String param) {
        List<String> raw = new ArrayList<>();
        if (vars instanceof Map<?, ?> m && m.get(param) instanceof String v) {
            raw.add(v);
        } else {
            String[] values = request.getParameterValues(param);
            if (values != null) {
                Arrays.stream(values).flatMap(v -> Arrays.stream(v.split(","))).map(String::strip)
                        .filter(v -> !v.isEmpty()).forEach(raw::add);
            }
        }
        List<UUID> ids = new ArrayList<>();
        for (String v : raw) {
            UUID id = uuid(v);
            if (id != null && !ids.contains(id)) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            ids.add(null);
        }
        return ids;
    }

    /** {@code v} as a UUID, null when it is not one (the handler answers 400). */
    private static UUID uuid(String v) {
        try {
            return UUID.fromString(v);
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }

    /** The declaration that applies: the method's ({@link Baseline} = none), else the class's. */
    static Entitled required(HandlerMethod hm) {
        if (hm.hasMethodAnnotation(Baseline.class)) {
            return null;
        }
        Entitled onMethod = hm.getMethodAnnotation(Entitled.class);
        if (onMethod != null) {
            return onMethod;
        }
        if (AnnotatedElementUtils.hasAnnotation(hm.getBeanType(), Baseline.class)) {
            return null;
        }
        return AnnotatedElementUtils.findMergedAnnotation(hm.getBeanType(), Entitled.class);
    }
}
