package vn.yourhrm.saas.internal.web.billing;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.billing.OwnershipTransferService;
import vn.yourhrm.saas.internal.application.billing.SelfService;
import vn.yourhrm.saas.internal.application.identity.StepUp;
import vn.yourhrm.saas.internal.infra.billing.OwnershipTransferStore.Transfer;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** Ownership transfer by the Tenant Owner and acceptance by the new owner (BR-SAAS-020). */
@RestController
@RequestMapping("/api/v1/saas/ownership-transfers")
class TenantOwnershipController {

    record StartBody(UUID toUserAccountId, String reason) {
    }

    private final OwnershipTransferService transfers;
    private final StepUp stepUp;

    TenantOwnershipController(OwnershipTransferService transfers, StepUp stepUp) {
        this.transfers = transfers;
        this.stepUp = stepUp;
    }

    /** The tenant's transfers: the owner's own and the offers addressed to the signed-in user. */
    @GetMapping
    @PublicEndpoint(reason = "Every signed-in user sees ownership offers addressed to them; the owner sees the rest")
    public List<Transfer> list() {
        UUID me = TenantContext.current().userAccountId();
        return transfers.own().stream()
                .filter(t -> me != null && (me.equals(t.toUserId()) || me.equals(t.fromUserId())
                        || me.equals(t.requestedByUser())))
                .toList();
    }

    @BlockedDuringImpersonation("OWNER_ONLY")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(value = SaasPermissions.OWNERSHIP_TRANSFER, tenantWide = true)
    public Transfer start(@RequestBody StartBody body) {
        String evidence = stepUp.require();
        TenantContext c = TenantContext.current();
        return SelfService.call("ownership", () -> transfers.start(c.tenantId(), c.userAccountId(),
                body == null ? null : body.toUserAccountId(), body == null ? null : body.reason(), evidence));
    }

    @BlockedDuringImpersonation("OWNER_ONLY")
    @PostMapping("/{transferId}/cancel")
    @RequiresPermission(value = SaasPermissions.OWNERSHIP_TRANSFER, tenantWide = true)
    public Transfer cancel(@PathVariable UUID transferId) {
        TenantContext c = TenantContext.current();
        return SelfService.call("ownership", () -> transfers.cancel(c.tenantId(), transferId, c.userAccountId()));
    }

    /** The named user accepts (step-up); only the addressee can, whatever their role. */
    @BlockedDuringImpersonation("OWNER_ONLY")
    @PostMapping("/{transferId}/accept")
    @PublicEndpoint(reason = "Only the user the offer names may accept it (checked), after step-up authentication")
    public Transfer accept(@PathVariable UUID transferId) {
        String evidence = stepUp.require();
        TenantContext c = TenantContext.current();
        return SelfService.call("ownership", () -> transfers.accept(c.tenantId(), transferId, c.userAccountId(),
                evidence));
    }
}
