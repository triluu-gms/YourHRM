package vn.yourhrm.saas.internal.domain.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle.Status;
import vn.yourhrm.shared.common.tenancy.TenantStates.Access;

class TenantLifecycleTest {

    @Test
    void onlyValidTransitionsAreAllowed() {
        Status active = Status.parse("ACTIVE");
        Status ro = Status.parse("SUSPENDED_READ_ONLY");
        Status locked = Status.parse("SUSPENDED_LOCKED");
        assertThat(TenantLifecycle.allowed(Status.parse("PROVISIONING"), active)).isTrue();
        assertThat(TenantLifecycle.allowed(active, ro)).isTrue();
        assertThat(TenantLifecycle.allowed(ro, locked)).isTrue();
        assertThat(TenantLifecycle.allowed(locked, active)).isTrue();
        assertThat(TenantLifecycle.allowed(active, active)).isFalse();
        assertThat(TenantLifecycle.allowed(active, Status.parse("PROVISIONING"))).isFalse();
        assertThat(TenantLifecycle.allowed(active, Status.parse("PURGED"))).isFalse();
        assertThat(TenantLifecycle.allowed(Status.parse("TERMINATED"), active)).isFalse();
    }

    @Test
    void accessFollowsTheState() {
        assertThat(TenantLifecycle.access(Status.parse("TRIAL"))).isEqualTo(Access.FULL);
        assertThat(TenantLifecycle.access(Status.parse("SUSPENDED_READ_ONLY"))).isEqualTo(Access.READ_ONLY);
        assertThat(TenantLifecycle.access(Status.parse("SUSPENDED_LOCKED"))).isEqualTo(Access.LOCKED);
        assertThat(TenantLifecycle.access(Status.parse("TERMINATING"))).isEqualTo(Access.LOCKED);
        assertThat(TenantLifecycle.access(Status.parse("PROVISIONING"))).isEqualTo(Access.UNAVAILABLE);
        assertThatThrownBy(() -> new Status("ACTIVE", "LOCKED")).isInstanceOf(IllegalArgumentException.class);
    }
}
