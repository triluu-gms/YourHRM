package vn.yourhrm.saas.internal.application.identity;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.tenant.IdentityProvisioning;
import vn.yourhrm.saas.internal.application.tenant.IdentityProvisioning.OrganizationPurge;
import vn.yourhrm.saas.internal.application.tenant.TenantLifecycleService;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.TenantRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The identity step of the tenant purge (P8). Only for a TERMINATED tenant (its 90 read-only days are over;
 * TERMINATED can only go on to PURGED), so a tenant that may still come back (TERMINATING → ACTIVE) never loses its
 * sign-in. The data purge job (not built yet) runs it before PURGED and puts the result in the purge certificate.
 * <ul>
 *   <li>DEDICATED (SP-8 decision c): deletes the tenant's own Keycloak realm, and with it every user, credential,
 *   session and the Organization of that tenant. It holds the realm sync's advisory lock, so a sync never writes to a
 *   realm being deleted.</li>
 *   <li>SHARED: deletes the tenant's Organization in the shared realm and the account of every member that belongs to
 *   no other Organization (credentials and sessions with it); a member of another Organization only loses this
 *   membership and is counted as kept.</li>
 * </ul>
 *
 * <p>Idempotent: {@code identity_purged_at} says when it was done (the realm name stays in
 * {@code saas.tenant.identity_realm}), a realm or Organization already missing counts as deleted, and a second call
 * changes nothing. The deletion and a failure are written to the platform audit ({@code IDENTITY_REALM_DELETED},
 * {@code IDENTITY_ORGANIZATION_DELETED}, {@code IDENTITY_PURGE_FAILED}; counts only, never a user); a failure leaves the
 * tenant as it was, to be run again (a partly purged Organization is finished by the next run).
 */
@Service
public class TenantIdentityPurgeService {

    private static final Logger log = LoggerFactory.getLogger(TenantIdentityPurgeService.class);

    /**
     * {@code status}: DELETED, NO_ORGANIZATION (a SHARED tenant without an Organization: nothing to delete, marked
     * done), ALREADY_DELETED or FAILED (with {@code error}). {@code realm} for a DEDICATED tenant; {@code organizationId}
     * and the user counts for a SHARED one.
     */
    public record IdentityPurge(UUID tenantId, String tier, String realm, String organizationId, Integer usersDeleted,
            Integer usersKept, String status, Instant purgedAt, String error) {
    }

    private final TenantStore store;
    private final IdentityProvisioning identity;
    private final PlatformAudit audit;
    private final TransactionTemplate tx;

    public TenantIdentityPurgeService(TenantStore store, IdentityProvisioning identity, PlatformAudit audit,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager tm) {
        this.store = store;
        this.identity = identity;
        this.audit = audit;
        this.tx = new TransactionTemplate(tm);
    }

    /** Deletes the tenant's identities; {@code reason} (e.g. the purge ticket) goes to the audit. */
    public IdentityPurge purge(UUID tenantId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required to purge a tenant's identity");
        }
        String why = reason.strip();
        return tx.execute(st -> {
            TenantRow t = store.lockTenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
            String realm = t.identityRealm();
            if (t.identityPurgedAt() != null) {
                return new IdentityPurge(tenantId, t.tier(), realm, null, null, null, "ALREADY_DELETED",
                        t.identityPurgedAt(), null);
            }
            if (!TenantLifecycle.TERMINATED.equals(t.state()) && !TenantLifecycle.PURGED.equals(t.state())) {
                throw ApiException.conflict("tenant-not-terminated", "Tenant " + t.slug() + " is " + t.state()
                        + ": its identities are deleted only once it is TERMINATED");
            }
            if (realm != null && !store.tryLock(TenantLifecycleService.realmLock(realm))) {
                throw ApiException.conflict("identity-realm-busy", "The realm " + realm + " is being synced");
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("tier", t.tier());
            d.put("realm", realm);
            d.put("reason", why);
            Optional<OrganizationPurge> org = Optional.empty();
            try {
                if (realm != null) {
                    identity.deleteRealm(realm);
                } else {
                    org = identity.purgeOrganization(null, tenantId);
                }
            } catch (RuntimeException e) {
                log.error("Purging the identities of tenant {} failed", t.slug(), e);
                String error = e.getClass().getSimpleName() + ": " + e.getMessage();
                d.put("error", error.length() > 500 ? error.substring(0, 500) : error);
                audit.record("IDENTITY_PURGE_FAILED", tenantId, d);
                return new IdentityPurge(tenantId, t.tier(), realm, null, null, null, "FAILED", null, error);
            }
            store.markIdentityPurged(tenantId);
            Instant at = store.tenant(tenantId).orElseThrow().identityPurgedAt();
            if (realm != null) {
                audit.record("IDENTITY_REALM_DELETED", tenantId, d);
                log.info("Deleted the identity realm {} of the terminated tenant {}", realm, t.slug());
                return new IdentityPurge(tenantId, t.tier(), realm, null, null, null, "DELETED", at, null);
            }
            if (org.isEmpty()) {
                audit.record("IDENTITY_ORGANIZATION_DELETED", tenantId, d);
                log.warn("The terminated tenant {} has no Organization in the shared realm", t.slug());
                return new IdentityPurge(tenantId, t.tier(), null, null, 0, 0, "NO_ORGANIZATION", at, null);
            }
            OrganizationPurge o = org.get();
            d.put("organizationId", o.organizationId());
            d.put("usersDeleted", o.usersDeleted());
            d.put("usersKept", o.usersKept());
            audit.record("IDENTITY_ORGANIZATION_DELETED", tenantId, d);
            log.info("Deleted the Organization of the terminated tenant {} ({} users deleted, {} kept)", t.slug(),
                    o.usersDeleted(), o.usersKept());
            return new IdentityPurge(tenantId, t.tier(), null, o.organizationId(), o.usersDeleted(), o.usersKept(),
                    "DELETED", at, null);
        });
    }
}
