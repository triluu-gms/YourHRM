package vn.yourhrm.saas.internal.web.billing;

import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.billing.OwnershipTransferService;
import vn.yourhrm.saas.internal.infra.billing.OwnershipTransferStore.Transfer;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Vendor-verified ownership transfers when the owner cannot be reached (BR-SAAS-020): four eyes. */
@RestController
@RequestMapping("/api/v1/platform/billing")
class PlatformOwnershipController {

    record TransferRequest(UUID toUserAccountId, String reason, String evidenceRef) {
    }

    record Decision(String note) {
    }

    private final OwnershipTransferService transfers;

    PlatformOwnershipController(OwnershipTransferService transfers) {
        this.transfers = transfers;
    }

    @GetMapping("/ownership-transfers")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public List<Transfer> list(@RequestParam(required = false) UUID tenantId) {
        return BillingOperatorCall.call(() -> transfers.list(tenantId));
    }

    @PostMapping("/tenants/{tenantId}/ownership-transfers")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public Transfer request(@PathVariable UUID tenantId, @RequestBody TransferRequest body) {
        return BillingOperatorCall.call(() -> transfers.requestVerified(tenantId,
                body == null ? null : body.toUserAccountId(), body == null ? null : body.reason(),
                body == null ? null : body.evidenceRef()));
    }

    @PostMapping("/tenants/{tenantId}/ownership-transfers/{transferId}/approve")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public Transfer approve(@PathVariable UUID tenantId, @PathVariable UUID transferId) {
        return BillingOperatorCall.call(() -> transfers.decideVerified(tenantId, transferId, true, null));
    }

    @PostMapping("/tenants/{tenantId}/ownership-transfers/{transferId}/reject")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public Transfer reject(@PathVariable UUID tenantId, @PathVariable UUID transferId,
            @RequestBody(required = false) Decision body) {
        return BillingOperatorCall.call(() -> transfers.decideVerified(tenantId, transferId, false,
                body == null ? null : body.note()));
    }
}
