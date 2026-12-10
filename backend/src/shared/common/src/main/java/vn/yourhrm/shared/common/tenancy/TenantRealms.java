package vn.yourhrm.shared.common.tenancy;

import java.util.Optional;
import java.util.UUID;

/**
 * Which Keycloak realm a tenant signs in through (ADR-0005, SP-8 decision c): a DEDICATED tenant has its own realm
 * ({@code yhrm-t-<slug>}, its own password / lockout / session policy); every other tenant uses the shared realm.
 * Resolved by the SaaS module from {@code saas.tenant.identity_realm}. The tenant resource server checks that a
 * token's issuer is the realm of the tenant the token names, so a token of one tenant's realm can never act for
 * another tenant.
 */
public interface TenantRealms {

    /** The tenant's own realm, or empty for a tenant of the shared realm. */
    Optional<String> dedicatedRealm(UUID tenantId);
}
