package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.identity.TenantIdentityPurgeService;
import vn.yourhrm.saas.internal.application.identity.TenantIdentityPurgeService.IdentityPurge;
import vn.yourhrm.saas.internal.application.tenant.BillingPartyService;
import vn.yourhrm.saas.internal.application.tenant.BillingPartyService.BillingPartyInput;
import vn.yourhrm.saas.internal.application.tenant.OwnerActivationService;
import vn.yourhrm.saas.internal.application.tenant.ProvisioningService;
import vn.yourhrm.saas.internal.application.tenant.ProvisioningService.ProvisionTenant;
import vn.yourhrm.saas.internal.application.tenant.TenantLifecycleService;
import vn.yourhrm.saas.internal.application.tenant.TenantLifecycleService.TenantView;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.Activation;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.BillingParty;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.Run;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.TenantRow;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Tenant lifecycle in the operator back-office (EP-SAAS-01): assisted provisioning (US-SAAS-004) and its progress,
 * state transitions with reason (US-SAAS-001/002), billing parties (US-SAAS-003) and the owner activation link
 * (US-SAAS-005).
 */
@RestController
@RequestMapping("/api/v1/platform/tenants")
class PlatformTenantLifecycleController {

    record ChangeState(String target, String reason) {
    }

    record PurgeRequest(String reason) {
    }

    private final TenantLifecycleService lifecycle;
    private final ProvisioningService provisioning;
    private final BillingPartyService billingParties;
    private final OwnerActivationService activations;
    private final TenantIdentityPurgeService identityPurge;
    private final TenantStore store;

    PlatformTenantLifecycleController(TenantLifecycleService lifecycle, ProvisioningService provisioning,
            BillingPartyService billingParties, OwnerActivationService activations,
            TenantIdentityPurgeService identityPurge, TenantStore store) {
        this.identityPurge = identityPurge;
        this.lifecycle = lifecycle;
        this.provisioning = provisioning;
        this.billingParties = billingParties;
        this.activations = activations;
        this.store = store;
    }

    @GetMapping
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public List<TenantRow> list(@RequestParam(required = false) String state,
            @RequestParam(required = false) Integer limit) {
        return OperatorCall.call(() -> lifecycle.list(state, limit));
    }

    /** Runs the provisioning saga; 201 with the run when it succeeded, 200 with the rolled-back run otherwise. */
    @PostMapping
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public ResponseEntity<Run> provision(@RequestBody ProvisionTenant body) {
        Run run = OperatorCall.call(() -> provisioning.provision(body));
        return ResponseEntity.status("SUCCEEDED".equals(run.status()) ? HttpStatus.CREATED : HttpStatus.OK)
                .body(run);
    }

    @GetMapping("/{tenantId}")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public TenantView get(@PathVariable UUID tenantId) {
        return OperatorCall.call(() -> lifecycle.get(tenantId));
    }

    /** US-SAAS-001: target ACTIVE, SUSPENDED_READ_ONLY, SUSPENDED_LOCKED, TERMINATING or TERMINATED; reason required. */
    @PostMapping("/{tenantId}/state")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public TenantView changeState(@PathVariable UUID tenantId, @RequestBody ChangeState body) {
        if (body == null) {
            throw ApiException.unprocessable("invalid-state", "target and reason are required");
        }
        return OperatorCall.call(() -> lifecycle.change(tenantId, body.target(), body.reason()));
    }

    /**
     * Purge, identity step (P8): deletes a TERMINATED tenant's identities, the own Keycloak realm of a DEDICATED tenant
     * or the Organization and its members of a SHARED one; idempotent, the result says DELETED, NO_ORGANIZATION,
     * ALREADY_DELETED or FAILED (run it again).
     */
    @PostMapping("/{tenantId}/purge/identity")
    @RequiresPlatformRole(PLATFORM_OPS)
    public IdentityPurge purgeIdentity(@PathVariable UUID tenantId, @RequestBody(required = false) PurgeRequest body) {
        return OperatorCall.call(() -> identityPurge.purge(tenantId, body == null ? null : body.reason()));
    }

    @GetMapping("/{tenantId}/provisioning-runs")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public List<Run> runs(@PathVariable UUID tenantId) {
        return OperatorCall.call(() -> store.runs(tenantId));
    }

    @GetMapping("/provisioning-runs/{runId}")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public Run run(@PathVariable UUID runId) {
        return OperatorCall.call(() -> store.run(runId)
                .orElseThrow(() -> ApiException.notFound("provisioning run", runId)));
    }

    @GetMapping("/{tenantId}/billing-parties")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public List<BillingParty> billingParties(@PathVariable UUID tenantId) {
        return OperatorCall.call(() -> billingParties.list(tenantId));
    }

    @PostMapping("/{tenantId}/billing-parties")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public List<BillingParty> addBillingParty(@PathVariable UUID tenantId, @RequestBody BillingPartyInput body) {
        return OperatorCall.call(() -> billingParties.add(tenantId, body));
    }

    @PutMapping("/{tenantId}/billing-parties/{partyId}")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public List<BillingParty> updateBillingParty(@PathVariable UUID tenantId, @PathVariable UUID partyId,
            @RequestParam int version, @RequestBody BillingPartyInput body) {
        return OperatorCall.call(() -> billingParties.update(tenantId, partyId, body, version));
    }

    @GetMapping("/{tenantId}/owner-activations")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public List<Activation> activations(@PathVariable UUID tenantId) {
        return OperatorCall.call(() -> activations.list(tenantId));
    }

    /** US-SAAS-005: the operator resends the owner's activation link (the previous one stops counting). */
    @PostMapping("/{tenantId}/owner-activations")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public List<Activation> resend(@PathVariable UUID tenantId) {
        return OperatorCall.call(() -> activations.resend(tenantId));
    }
}
