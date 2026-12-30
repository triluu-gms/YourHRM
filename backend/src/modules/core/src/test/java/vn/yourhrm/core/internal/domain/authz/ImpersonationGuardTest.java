package vn.yourhrm.core.internal.domain.authz;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ImpersonationGuardTest {

    @Test
    void readsAlwaysPassWritesNeedReadWrite() {
        assertThat(ImpersonationGuard.refusal("GET", "/api/v1/pay/runs/1/approve", false)).isNull();
        assertThat(ImpersonationGuard.refusal("POST", "/api/v1/core/org-unit-types", false))
                .isEqualTo("IMPERSONATION_READ_ONLY");
        assertThat(ImpersonationGuard.refusal("POST", "/api/v1/core/org-unit-types", true)).isNull();
    }

    @Test
    void approvalsCredentialsPayReleaseAndSigningAreNeverAllowed() {
        for (String path : new String[] {"/api/v1/core/workflow/tasks/1/actions", "/api/v1/saas/identity/me/password",
                "/api/v1/pay/runs/1/approve", "/api/v1/pay/runs/1/release", "/api/v1/pay/bank-files",
                "/api/v1/core/documents/1/sign", "/api/v1/ppl/contracts/1/e-sign"}) {
            assertThat(ImpersonationGuard.refusal("POST", path, true)).as(path).isEqualTo("IMPERSONATION_BLOCKED_ACTION");
        }
        assertThat(ImpersonationGuard.permissionAllowed("APPROVE")).isFalse();
        assertThat(ImpersonationGuard.permissionAllowed("ADMIN")).isFalse();
        assertThat(ImpersonationGuard.permissionAllowed("UPDATE")).isTrue();
    }

    @Test
    void exportsCredentialsAndOwnerActionsAreRefusedByDecisionsDdev3_07_08() {
        // exports and downloads: reads included
        for (String path : new String[] {"/api/v1/saas/reports/people.list/export", "/api/v1/saas/files/1/download",
                "/api/v1/saas/identity/security-report.csv", "/api/v1/saas/me/privacy/requests/1/export",
                "/api/v1/pay/bank-files/1"}) {
            assertThat(ImpersonationGuard.refusal("GET", path, true)).as(path).isEqualTo("IMPERSONATION_BLOCKED_EXPORT");
        }
        for (String path : new String[] {"/api/v1/saas/api-clients", "/api/v1/saas/api-clients/1/rotate",
                "/api/v1/saas/webhooks/1", "/api/v1/saas/integrations/1/secret"}) {
            assertThat(ImpersonationGuard.refusal("POST", path, true)).as(path).isEqualTo("IMPERSONATION_BLOCKED_CREDENTIAL");
            assertThat(ImpersonationGuard.refusal("DELETE", path, true)).as(path).isEqualTo("IMPERSONATION_BLOCKED_CREDENTIAL");
        }
        assertThat(ImpersonationGuard.refusal("GET", "/api/v1/saas/webhooks", true)).isNull();
        for (String path : new String[] {"/api/v1/saas/lifecycle/offboarding", "/api/v1/saas/ownership-transfers",
                "/api/v1/saas/subscription/plan-change", "/api/v1/saas/billing/payment-methods"}) {
            assertThat(ImpersonationGuard.refusal("POST", path, true)).as(path).isEqualTo("IMPERSONATION_BLOCKED_OWNER_ACTION");
        }
        assertThat(ImpersonationGuard.BLOCKED).contains("IMPERSONATION_BLOCKED_EXPORT", "IMPERSONATION_BLOCKED_ACTION");
        assertThat(ImpersonationGuard.BLOCKED).doesNotContain("IMPERSONATION_READ_ONLY");
    }
}
