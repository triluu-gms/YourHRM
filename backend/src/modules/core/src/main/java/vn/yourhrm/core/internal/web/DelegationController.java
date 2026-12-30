package vn.yourhrm.core.internal.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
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
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.DelegationService;
import vn.yourhrm.core.internal.application.DelegationService.CreateCommand;
import vn.yourhrm.core.internal.application.DelegationService.DelegationView;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Approval delegation (BR-CORE-055): every user manages their own ("my delegations", given and received); holders of
 * {@code core.workflow.reassign} tenant-wide see and manage everyone's.
 */
@RestController
@RequestMapping("/api/v1/core/workflow/delegations")
class DelegationController {

    private final DelegationService delegations;

    DelegationController(DelegationService delegations) {
        this.delegations = delegations;
    }

    record CreateRequest(@NotNull UUID delegateUserId, @Size(max = 50) List<String> processTypeCodes,
            boolean includePending, @NotNull LocalDate validFrom, LocalDate validTo, @Size(max = 1000) String reason) {

        CreateCommand command() {
            return new CreateCommand(delegateUserId, processTypeCodes, includePending, validFrom, validTo, reason);
        }
    }

    record AdminCreateRequest(@NotNull UUID delegatorUserId, @NotNull UUID delegateUserId,
            @Size(max = 50) List<String> processTypeCodes, boolean includePending, @NotNull LocalDate validFrom,
            LocalDate validTo, @Size(max = 1000) String reason) {
    }

    @GetMapping("/mine")
    @PublicEndpoint(reason = "Every user sees the delegations they gave or received")
    public List<DelegationView> mine() {
        return delegations.mine();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PublicEndpoint(reason = "Every user delegates their own approvals; the service binds the caller as delegator")
    public DelegationView create(@Valid @RequestBody CreateRequest req) {
        return delegations.createMine(req.command());
    }

    @PostMapping("/{delegationId}/revoke")
    @PublicEndpoint(reason = "Only the delegator; checked by the service")
    public DelegationView revoke(@PathVariable UUID delegationId) {
        return delegations.revoke(delegationId, false);
    }

    @GetMapping
    @RequiresPermission(value = CorePermissions.WORKFLOW_REASSIGN, tenantWide = true)
    public List<DelegationView> all(@RequestParam(name = "status", required = false) String status) {
        return delegations.all(status);
    }

    @PostMapping("/admin")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(value = CorePermissions.WORKFLOW_REASSIGN, tenantWide = true)
    public DelegationView createFor(@Valid @RequestBody AdminCreateRequest req) {
        return delegations.createFor(req.delegatorUserId(), new CreateCommand(req.delegateUserId(),
                req.processTypeCodes(), req.includePending(), req.validFrom(), req.validTo(), req.reason()));
    }

    @PostMapping("/{delegationId}/admin-revoke")
    @RequiresPermission(value = CorePermissions.WORKFLOW_REASSIGN, tenantWide = true)
    public DelegationView adminRevoke(@PathVariable UUID delegationId) {
        return delegations.revoke(delegationId, true);
    }
}
