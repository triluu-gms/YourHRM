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
}
