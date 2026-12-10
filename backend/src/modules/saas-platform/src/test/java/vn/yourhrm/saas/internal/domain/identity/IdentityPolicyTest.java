package vn.yourhrm.saas.internal.domain.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class IdentityPolicyTest {

    @Test
    void defaultsAreTheStoryDefaultsAndValid() {
        IdentityPolicy p = IdentityPolicy.defaults();
        assertThat(p.passwordMinLength()).isEqualTo(10);
        assertThat(p.passwordHistory()).isEqualTo(5);
        assertThat(p.lockoutMaxFailures()).isEqualTo(5);
        assertThat(p.lockoutMinutes()).isEqualTo(15);
        assertThat(p.sessionIdleMinutes()).isEqualTo(30);
        assertThat(p.violations()).isEmpty();
    }

    @Test
    void violationsListEveryBrokenRule() {
        IdentityPolicy p = new IdentityPolicy(7, 3, 3, 3, 3, 30, 0, true, 1, 0, Set.of("bad code"), false, true,
                600, 2, 0, 0, -1);
        assertThat(p.violations()).containsOnlyKeys("passwordMinLength", "complexity", "passwordHistory",
                "passwordMaxAgeDays", "lockoutMaxFailures", "lockoutMinutes", "mfaExtraRoleCodes",
                "sessionIdleMinutes", "sessionMaxConcurrent", "activationLinkHours", "activationMaxResends");
    }

    @Test
    void mfaIsRequiredByPrivilegedOrExtraRoleOrEssSetting() {
        IdentityPolicy p = new IdentityPolicy(10, 1, 1, 1, 0, 5, null, true, 5, 15, Set.of("PAYROLL_CLERK"), false,
                true, 30, 10, null, 72, 3);
        assertThat(p.mfaRequired(Set.of("TENANT_OWNER"), Set.of("TENANT_OWNER"), false)).isTrue();
        assertThat(p.mfaRequired(Set.of("PAYROLL_CLERK"), Set.of(), false)).isTrue();
        assertThat(p.mfaRequired(Set.of(), Set.of("TENANT_OWNER"), true)).isFalse();
        IdentityPolicy ess = new IdentityPolicy(10, 1, 1, 1, 0, 5, null, true, 5, 15, Set.of(), true, true, 30, 10,
                null, 72, 3);
        assertThat(ess.mfaRequired(Set.of(), Set.of(), true)).isTrue();
    }
}
