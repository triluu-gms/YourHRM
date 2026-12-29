package vn.yourhrm.shared.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** D-dev3-14: the organization claim must name exactly one Organization, whose yhrm_tenant_id is the tenant. */
class OrganizationClaimTest {

    private final UUID tenant = UUID.randomUUID();

    @Test
    void oneOrganizationNamesTheTenant() {
        var org = TenantContextFilter.organizationTenant(
                Map.of("acme", Map.of("id", "o1", "yhrm_tenant_id", List.of(tenant.toString()))));
        assertThat(org.problem()).isNull();
        assertThat(org.tenantId()).isEqualTo(tenant);
        assertThat(TenantContextFilter.organizationTenant(Map.of("acme", Map.of("yhrm_tenant_id", tenant.toString())))
                .tenantId()).isEqualTo(tenant);
    }

    @Test
    void noneOrSeveralOrganizationsAreRefusedNeverGuessed() {
        assertThat(TenantContextFilter.organizationTenant(Map.of()).problem()).isEqualTo("organization-required");
        assertThat(TenantContextFilter.organizationTenant(List.of()).problem()).isEqualTo("organization-required");
        assertThat(TenantContextFilter.organizationTenant(Map.of(
                "acme", Map.of("yhrm_tenant_id", List.of(tenant.toString())),
                "beta", Map.of("yhrm_tenant_id", List.of(UUID.randomUUID().toString())))).problem())
                .isEqualTo("organization-ambiguous");
        assertThat(TenantContextFilter.organizationTenant(List.of("acme", "beta")).problem())
                .isEqualTo("organization-ambiguous");
    }

    @Test
    void anOrganizationWithoutATenantAttributeIsRefused() {
        assertThat(TenantContextFilter.organizationTenant(List.of("acme")).problem())
                .isEqualTo("organization-tenant-unknown");
        assertThat(TenantContextFilter.organizationTenant(Map.of("acme", Map.of("id", "o1"))).problem())
                .isEqualTo("organization-tenant-unknown");
        assertThat(TenantContextFilter.organizationTenant(Map.of("acme", Map.of("yhrm_tenant_id", List.of("a", "b"))))
                .problem()).isEqualTo("organization-tenant-unknown");
    }
}
