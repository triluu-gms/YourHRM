package vn.yourhrm.saas.internal.infra.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** D-dev2-19: an existing identity joins a second Organization (a sandbox) and keeps the first. */
class InMemoryIdentityProvisioningTest {

    @Test
    void anExistingIdentityJoinsAnotherOrganization() {
        InMemoryIdentityProvisioning p = new InMemoryIdentityProvisioning();
        String prod = p.createOrganization(null, UUID.randomUUID(), "acme", "Acme");
        String sandbox = p.createOrganization(null, UUID.randomUUID(), "acme-sbx", "Acme sandbox");
        UUID owner = p.inviteOwner(null, prod, "owner@acme.vn", "Owner", "vi");
        p.addOrganizationMember(null, sandbox, owner);
        p.addOrganizationMember(null, sandbox, owner);
        assertThat(p.isMember(prod, owner)).isTrue();
        assertThat(p.isMember(sandbox, owner)).isTrue();
        assertThatThrownBy(() -> p.addOrganizationMember(null, "nope", owner)).isInstanceOf(IllegalStateException.class);
        p.failNext("addOrganizationMember");
        assertThatThrownBy(() -> p.addOrganizationMember(null, sandbox, owner)).isInstanceOf(RuntimeException.class);
    }
}
