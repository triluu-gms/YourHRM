package vn.yourhrm.shared.common.tenancy;

import java.util.UUID;

/**
 * The lifecycle state of a tenant as it bears on access (BR-SAAS-001, US-SAAS-002, ADR-0011 §6), resolved by the SaaS
 * module from {@code saas.tenant}; modules only read. Every tenant HTTP request passes the guard of {@code shared.auth}
 * that applies it; a module's own scheduler asks {@link #of(UUID)} before it starts work for a tenant.
 *
 * <ul>
 *   <li>{@link Access#FULL}: TRIAL, ACTIVE.</li>
 *   <li>{@link Access#READ_ONLY}: SUSPENDED read-only. Reads work; writes are refused with {@code tenant-read-only}
 *       except the allow-list (own payslip and PIT certificate, owner export, DSR); jobs are paused.</li>
 *   <li>{@link Access#LOCKED}: SUSPENDED locked, TERMINATING. Only the Tenant Owner may read; everyone else gets
 *       {@code tenant-locked}; the allow-list stays open; jobs are paused.</li>
 *   <li>{@link Access#UNAVAILABLE}: PROVISIONING, TERMINATED, PURGED. Nothing is served.</li>
 * </ul>
 */
public interface TenantStates {

    enum Access {
        FULL, READ_ONLY, LOCKED, UNAVAILABLE
    }

    /**
     * @param state           {@code saas.tenant.state}
     * @param suspensionMode  READ_ONLY | LOCKED while SUSPENDED, else null
     * @param ownerIdentityId Keycloak user id of the Tenant Owner, null when unknown
     */
    record TenantAccess(UUID tenantId, String state, String suspensionMode, Access access, UUID ownerIdentityId) {

        /** Ordinary writes and new work (US-SAAS-002). */
        public boolean mayWrite() {
            return access == Access.FULL;
        }

        /** Scheduled / background jobs that are not on the allow-list (ADR-0011 §6). */
        public boolean mayRunJobs() {
            return access == Access.FULL;
        }

        /** A tenant with no {@code saas.tenant} row (tests, the sentinel tenant) is not restricted. */
        public static TenantAccess unrestricted(UUID tenantId) {
            return new TenantAccess(tenantId, null, null, Access.FULL, null);
        }
    }

    /** The access of {@code tenantId}; may be cached for a few seconds. */
    TenantAccess of(UUID tenantId);
}
