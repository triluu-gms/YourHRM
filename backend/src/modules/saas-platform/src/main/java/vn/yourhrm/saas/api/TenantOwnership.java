package vn.yourhrm.saas.api;

import java.util.UUID;

/**
 * Moves the TENANT_OWNER role when a tenant's ownership is transferred (BR-SAAS-020). Declared by SaaS, implemented
 * by Core (roles are Core's); called inside the tenant's {@code TenantContext} without a user account, in Core's own
 * transaction. Idempotent: the new owner keeps one active assignment, the former owner none.
 */
public interface TenantOwnership {

    /** Grants TENANT_OWNER (tenant-wide, from today) to {@code toUserAccountId}, ends it for {@code fromUserAccountId}. */
    void moveOwnerRole(UUID fromUserAccountId, UUID toUserAccountId);
}
