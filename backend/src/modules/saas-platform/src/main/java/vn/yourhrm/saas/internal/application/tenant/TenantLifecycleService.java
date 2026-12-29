package vn.yourhrm.saas.internal.application.tenant;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import vn.yourhrm.saas.api.TenantStateChanged;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.lifecycle.OffboardingLifecycle;
import vn.yourhrm.saas.internal.application.tenant.IdentityProvisioning.OrganizationAccess;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle.Status;
import vn.yourhrm.saas.internal.infra.PlatformOutbox;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.TenantRow;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.Transition;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Tenant lifecycle (BR-SAAS-001, US-SAAS-001/002): valid transitions only, each one logged with actor, reason and time
 * in {@code saas.tenant_state_transition} and published as {@code saas.TenantStateChanged}. P1 sets states by hand
 * (operator back-office); trial expiry and dunning automation are P2. PURGED is reserved for the purge job (P2).
 *
 * <p>Sign-in follows the state (P8 "login blocked"): entering TERMINATING (or TERMINATED) closes it and ends the
 * sessions, going back to ACTIVE opens it again. A DEDICATED tenant's own realm (SP-8 decision c) is disabled; a
 * SHARED tenant cannot close the shared realm, so the accounts that belong to it only are disabled (and only those
 * are enabled again; {@code IDENTITY_SIGN_IN_CLOSED} / {@code IDENTITY_SIGN_IN_OPENED} with the counts). The
 * identity provider is called inside the transition's transaction, so a failure refuses the transition (502
 * {@code identity-provider-unavailable}) and nothing changes; should the commit fail after the call, the realm sync
 * job puts the realm back in line with the state. Each change is in the platform audit ({@code IDENTITY_REALM_DISABLED}
 * / {@code IDENTITY_REALM_ENABLED}).
 */
@Service
public class TenantLifecycleService {

    public record TenantView(TenantRow tenant, List<Transition> transitions) {
    }

    private static final Logger log = LoggerFactory.getLogger(TenantLifecycleService.class);

    /** States in which a tenant's users may not sign in (P8). */
    private static final Set<String> SIGN_IN_CLOSED = Set.of(TenantLifecycle.TERMINATING, TenantLifecycle.TERMINATED,
            TenantLifecycle.PURGED);

    /** The advisory lock key shared with the realm sync and the purge, so only one of them writes a realm. */
    public static String realmLock(String realm) {
        return "identity-realm-sync:" + realm;
    }

    /** True when a tenant in {@code state} may sign in through its own realm. */
    public static boolean signInOpen(String state) {
        return !SIGN_IN_CLOSED.contains(state);
    }

    private final TenantStore store;
    private final PlatformOutbox outbox;
    private final SaasTenantStates states;
    private final BusinessClock clock;
    private final IdentityProvisioning identity;
    private final PlatformAudit audit;
    private final ObjectProvider<OffboardingLifecycle> offboarding;

    public TenantLifecycleService(TenantStore store, PlatformOutbox outbox, SaasTenantStates states,
            BusinessClock clock, IdentityProvisioning identity, PlatformAudit audit,
            ObjectProvider<OffboardingLifecycle> offboarding) {
        this.offboarding = offboarding;
        this.identity = identity;
        this.audit = audit;
        this.store = store;
        this.outbox = outbox;
        this.states = states;
        this.clock = clock;
    }

    @PlatformTransactional(readOnly = true)
    public List<TenantRow> list(String state, Integer limit) {
        return store.tenants(state, limit == null ? 100 : Math.min(Math.max(limit, 1), 500));
    }

    @PlatformTransactional(readOnly = true)
    public TenantView get(UUID tenantId) {
        TenantRow t = store.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        return new TenantView(t, store.transitions(tenantId));
    }

    /** An operator's transition to {@code target} (e.g. SUSPENDED_READ_ONLY) with a mandatory reason. */
    @PlatformTransactional
    public TenantView change(UUID tenantId, String target, String reason) {
        Status to;
        try {
            to = Status.parse(target);
        } catch (IllegalArgumentException e) {
            throw ApiException.unprocessable("invalid-state", e.getMessage());
        }
        if (TenantLifecycle.PURGED.equals(to.state()) || TenantLifecycle.PROVISIONING.equals(to.state())) {
            throw ApiException.unprocessable("invalid-transition",
                    to.state() + " is set by provisioning / the purge job only");
        }
        transition(tenantId, to, reason, true);
        return get(tenantId);
    }

    /**
     * Moves the tenant to {@code to} inside the caller's platform transaction; {@code checked} = refuse a transition
     * the state machine does not allow. Returns the transition id.
     */
    public UUID transition(UUID tenantId, Status to, String reason, boolean checked) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required for a tenant state change");
        }
        TenantRow t = store.lockTenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        Status from = new Status(t.state(), t.suspensionMode());
        if (checked && !TenantLifecycle.allowed(from, to)) {
            throw ApiException.conflict("invalid-transition",
                    "Tenant " + t.slug() + " cannot go from " + from.label() + " to " + to.label());
        }
        UUID operator = PlatformContext.operatorId();
        followRealm(t, from.state(), to.state(), reason.strip());
        store.setState(tenantId, to.state(), to.mode(), operator);
        offboarding.ifAvailable(o -> o.onTransition(tenantId, from.state(), to.state()));   // P8 retention + export
        UUID id = store.insertTransition(tenantId, from.state(), from.mode(), to.state(), to.mode(), reason.strip(),
                operator);
        outbox.publish(new TenantStateChanged(tenantId, from.state(), from.mode(), to.state(), to.mode(), id,
                clock.today()));
        evictAfterCommit(tenantId);
        return id;
    }

    /**
     * Opens / closes sign-in when the transition changes whether the tenant's users may sign in: the own realm of a
     * DEDICATED tenant, the accounts of a SHARED tenant's Organization ({@link IdentityProvisioning#setOrganizationSignIn}).
     * Not for a provisioning roll-back (from PROVISIONING: the saga deletes the identities), nor once the purge deleted
     * them.
     */
    private void followRealm(TenantRow t, String from, String to, String reason) {
        if (t.identityPurgedAt() != null || TenantLifecycle.PROVISIONING.equals(from)
                || signInOpen(from) == signInOpen(to)) {
            return;
        }
        boolean open = signInOpen(to);
        String realm = t.identityRealm();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("realm", realm);
        detail.put("fromState", from);
        detail.put("toState", to);
        detail.put("reason", reason);
        if (realm != null) {
            if (!store.tryLock(realmLock(realm))) {
                throw ApiException.conflict("identity-realm-busy", "The realm " + realm + " is being synced; retry");
            }
            boolean found = call(t, open, () -> identity.setRealmEnabled(realm, open), null);
            if (!found) {
                log.warn("The identity realm {} of tenant {} is missing in the identity provider", realm, t.slug());
            }
            detail.put("realmFound", found);
            audit.record(open ? "IDENTITY_REALM_ENABLED" : "IDENTITY_REALM_DISABLED", t.id(), detail);
            return;
        }
        // SHARED: the shared realm stays open; the tenant's own accounts are closed / opened. Should closing fail
        // half-way, the accounts closed so far are opened again (best effort) before the transition is refused.
        Optional<OrganizationAccess> access = call(t, open, () -> identity.setOrganizationSignIn(null, t.id(), open),
                open ? null : () -> identity.setOrganizationSignIn(null, t.id(), true));
        if (access.isEmpty()) {
            log.warn("Tenant {} has no Organization in the shared realm: no account to {}", t.slug(),
                    open ? "open" : "close");
        }
        access.ifPresent(a -> {
            detail.put("organizationId", a.organizationId());
            detail.put("accountsChanged", a.changed());
            detail.put("accountsLeftOpen", a.skipped());
        });
        audit.record(open ? "IDENTITY_SIGN_IN_OPENED" : "IDENTITY_SIGN_IN_CLOSED", t.id(), detail);
    }

    private <T> T call(TenantRow t, boolean open, Supplier<T> op, Runnable undo) {
        try {
            return op.get();
        } catch (RuntimeException e) {
            log.error("Could not {} sign-in for tenant {}", open ? "open" : "close", t.slug(), e);
            if (undo != null) {
                try {
                    undo.run();
                } catch (RuntimeException again) {
                    log.error("Re-opening the accounts of tenant {} failed too; the next transition retries it",
                            t.slug(), again);
                }
            }
            throw new ApiException(HttpStatus.BAD_GATEWAY, "identity-provider-unavailable", "Sign-in of tenant "
                    + t.slug() + " could not be " + (open ? "opened" : "closed") + "; the state was not changed",
                    Map.of());
        }
    }

    /** The creation of the tenant row (no previous state). */
    public void created(UUID tenantId, String reason) {
        UUID id = store.insertTransition(tenantId, null, null, TenantLifecycle.PROVISIONING, null, reason,
                PlatformContext.operatorId());
        outbox.publish(new TenantStateChanged(tenantId, null, null, TenantLifecycle.PROVISIONING, null, id,
                clock.today()));
    }

    private void evictAfterCommit(UUID tenantId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    states.evict(tenantId);
                }
            });
        } else {
            states.evict(tenantId);
        }
    }
}
