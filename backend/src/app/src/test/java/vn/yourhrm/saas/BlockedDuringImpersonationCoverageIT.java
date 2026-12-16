package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.support.IntegrationTest;

/**
 * D-dev3-13: every known sensitive endpoint carries {@link BlockedDuringImpersonation}. The list grows as the branches
 * merge (Dev1 subscription / payment / ownership transfer, Dev2 offboarding / tenant export / purge, Dev4 API clients /
 * webhooks / connectors, Core / People / Payroll approvals, password / MFA, pay release, bank files, signing).
 */
class BlockedDuringImpersonationCoverageIT extends IntegrationTest {

    /** "METHOD pattern" of the sensitive endpoints known so far. */
    static final Set<String> SENSITIVE = Set.of(
            // SSO connections and policy: OAuth secrets, who must sign in through SSO (BR-SAAS-040/041)
            "POST /api/v1/saas/identity/sso/connections",
            "PUT /api/v1/saas/identity/sso/connections/{id}",
            "POST /api/v1/saas/identity/sso/connections/{id}/push",
            "DELETE /api/v1/saas/identity/sso/connections/{id}",
            "PUT /api/v1/saas/identity/sso/policy",
            // password / MFA policy of the tenant, MFA reset and enforcement
            "PUT /api/v1/saas/identity/policy",
            "POST /api/v1/saas/identity/users/{userAccountId}/mfa/reset",
            "POST /api/v1/saas/identity/mfa/enforce",
            // the person's own account links (BR-SAAS-044)
            "POST /api/v1/saas/identity/me/links/code",
            "POST /api/v1/saas/identity/me/links",
            "DELETE /api/v1/saas/identity/me/links/{id}",
            // exports
            "GET /api/v1/saas/identity/security-report.csv");

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    @Test
    void everyKnownSensitiveEndpointIsMarked() {
        Set<String> found = new TreeSet<>();
        Set<String> unmarked = new TreeSet<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mappings.getHandlerMethods().entrySet()) {
            HandlerMethod hm = e.getValue();
            boolean marked = AnnotatedElementUtils.hasAnnotation(hm.getMethod(), BlockedDuringImpersonation.class)
                    || AnnotatedElementUtils.hasAnnotation(hm.getBeanType(), BlockedDuringImpersonation.class);
            for (var method : e.getKey().getMethodsCondition().getMethods()) {
                for (String pattern : e.getKey().getPatternValues()) {
                    String key = method.name() + " " + pattern;
                    if (SENSITIVE.contains(key)) {
                        found.add(key);
                        if (!marked) {
                            unmarked.add(key);
                        }
                    }
                }
            }
        }
        assertThat(found).as("sensitive endpoints that exist").containsExactlyInAnyOrderElementsOf(SENSITIVE);
        assertThat(unmarked).as("sensitive endpoints without @BlockedDuringImpersonation").isEmpty();
    }
}
