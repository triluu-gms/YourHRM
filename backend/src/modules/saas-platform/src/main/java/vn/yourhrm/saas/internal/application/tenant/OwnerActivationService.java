package vn.yourhrm.saas.internal.application.tenant;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.Activation;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.TenantRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The Tenant Owner's activation (US-SAAS-005, BR-SAAS-039). Keycloak sends the single-use, time-limited action link
 * (default 72 h) with which the owner sets a password and enrols MFA before the first access; SaaS never sees a
 * credential. This service tracks the link (one PENDING at a time: a resend supersedes it), and records the
 * activation when the owner, signed in, confirms it and the identity provider reports the setup complete. Every
 * send and the activation are written to {@code saas.platform_audit_event}.
 */
@Service
public class OwnerActivationService {

    private final TenantStore store;
    private final IdentityProvisioning identity;
    private final ProvisioningService provisioning;
    private final JsonMapper json;

    public OwnerActivationService(TenantStore store, IdentityProvisioning identity, ProvisioningService provisioning,
            JsonMapper json) {
        this.store = store;
        this.identity = identity;
        this.provisioning = provisioning;
        this.json = json;
    }

    @PlatformTransactional(readOnly = true)
    public List<Activation> list(UUID tenantId) {
        store.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        return store.activations(tenantId);
    }

    /** Operator: a new link; the pending one stops counting. */
    @PlatformTransactional
    public List<Activation> resend(UUID tenantId) {
        TenantRow t = store.lockTenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        List<Activation> all = store.activations(tenantId);
        if (all.stream().anyMatch(a -> "ACTIVATED".equals(a.status()))) {
            throw ApiException.conflict("already-activated", "The owner of " + t.slug() + " has already activated");
        }
        Activation last = all.isEmpty() ? null : all.getLast();
        if (t.ownerIdentityId() == null || last == null) {
            throw ApiException.conflict("no-owner", "Tenant " + t.slug() + " has no invited owner");
        }
        identity.sendActivation(t.identityRealm(), t.ownerIdentityId(), provisioning.activationLifespan(),
                provisioning.activationRedirect());
        store.insertActivation(tenantId, t.ownerIdentityId(), last.email(),
                Instant.now().plus(provisioning.activationLifespan()), PlatformContext.operatorId());
        store.platformAudit(PlatformContext.operatorId(), tenantId, "OWNER_ACTIVATION_SENT", "{}");
        return store.activations(tenantId);
    }

    /** The signed-in owner confirms the activation (bound TenantContext). */
    @PlatformTransactional
    public Activation confirm() {
        TenantContext ctx = TenantContext.current();
        Activation a = store.pendingActivation(ctx.tenantId(), true)
                .orElseThrow(() -> ApiException.conflict("no-pending-activation", "No activation link is pending"));
        if (ctx.identityId() == null || !a.identityId().toString().equalsIgnoreCase(ctx.identityId())) {
            throw ApiException.conflict("not-the-owner", "The activation belongs to the invited Tenant Owner");
        }
        if (Instant.now().isAfter(a.expiresAt())) {
            throw ApiException.conflict("activation-expired",
                    "The activation link expired; ask the operator to send a new one");
        }
        String realm = store.tenant(ctx.tenantId()).map(TenantRow::identityRealm).orElse(null);
        if (!identity.setupComplete(realm, a.identityId())) {
            throw ApiException.conflict("activation-incomplete", "Set a password and enrol MFA first");
        }
        store.markActivated(ctx.tenantId(), a.id());
        store.platformAudit(null, ctx.tenantId(), "OWNER_ACTIVATED",
                json.writeValueAsString(Map.of("activationId", a.id(), "identityId", a.identityId())));
        return store.activations(ctx.tenantId()).stream().filter(x -> x.id().equals(a.id())).findFirst()
                .orElseThrow();
    }
}
