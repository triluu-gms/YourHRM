package vn.yourhrm.saas.internal.web.lifecycle;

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
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.lifecycle.LegalHoldService;
import vn.yourhrm.saas.internal.application.lifecycle.LegalHoldService.HoldRequest;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.Hold;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** The DPO's legal holds on a data category or a data subject (BR-SAAS-082: the retention job skips them). */
@RestController
@RequestMapping("/api/v1/saas/privacy/legal-holds")
class LegalHoldController {

    record Reason(String reason) {
    }

    private final LegalHoldService holds;

    LegalHoldController(LegalHoldService holds) {
        this.holds = holds;
    }

    @GetMapping
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public List<Hold> list(@RequestParam(defaultValue = "false") boolean activeOnly) {
        return holds.myHolds(activeOnly);
    }

    @BlockedDuringImpersonation("OWNER_ONLY")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.LEGAL_HOLD_UPDATE)
    public Hold place(@RequestBody HoldRequest body) {
        return holds.placeAsTenant(body);
    }

    @BlockedDuringImpersonation("OWNER_ONLY")
    @PostMapping("/{id}/release")
    @RequiresPermission(SaasPermissions.LEGAL_HOLD_UPDATE)
    public Hold release(@PathVariable UUID id, @RequestBody Reason body) {
        return holds.releaseAsTenant(id, body == null ? null : body.reason());
    }
}
