package vn.yourhrm.core.internal.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.RoleAssignmentService.GrantCommand;
import vn.yourhrm.core.internal.application.RoleGrantService;
import vn.yourhrm.core.internal.application.RoleGrantService.RequestView;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.auth.api.ScopeType;

/** Time-bound grants of privileged roles waiting for approval (BR-CORE-036). */
@RestController
@RequestMapping("/api/v1/core")
class RoleGrantRequestController {

    private final RoleGrantService grants;

    RoleGrantRequestController(RoleGrantService grants) {
        this.grants = grants;
    }

    record SubmitRequest(@NotNull UUID roleId, @NotNull ScopeType scopeType, Set<UUID> scopeIds,
            Boolean includeSubtree, LocalDate validFrom, LocalDate validTo, @NotBlank String reason,
            RoleAssignmentController.ScopeRuleBody scopeRule) {
    }

    @GetMapping("/role-grant-requests")
    @RequiresPermission(value = CorePermissions.ROLE_ASSIGNMENT_VIEW, tenantWide = true)
    public List<RequestView> list(@RequestParam(name = "userId", required = false) UUID userId,
            @RequestParam(name = "status", required = false) String status) {
        return grants.list(userId, status);
    }

    @GetMapping("/role-grant-requests/{id}")
    @RequiresPermission(value = CorePermissions.ROLE_ASSIGNMENT_VIEW, tenantWide = true)
    public RequestView get(@PathVariable UUID id) {
        return grants.get(id);
    }

    /** Files a grant request explicitly (any role; a privileged role is routed here by the grant endpoint too). */
    @PostMapping("/users/{userId}/role-grant-requests")
    @RequiresPermission(value = CorePermissions.ROLE_ASSIGNMENT_CREATE, tenantWide = true)
    public ResponseEntity<RequestView> submit(@PathVariable UUID userId, @Valid @RequestBody SubmitRequest req) {
        RequestView v = grants.submit(userId, new GrantCommand(req.roleId(), req.scopeType(), req.scopeIds(),
                req.includeSubtree(), req.validFrom(), req.validTo(),
                RoleAssignmentController.ScopeRuleBody.toRule(req.scopeRule())), req.reason());
        return ResponseEntity.created(URI.create("/api/v1/core/role-grant-requests/" + v.id())).body(v);
    }

    @PostMapping("/role-grant-requests/{id}/withdraw")
    @RequiresPermission(value = CorePermissions.ROLE_ASSIGNMENT_CREATE, tenantWide = true)
    public RequestView withdraw(@PathVariable UUID id) {
        return grants.withdraw(id);
    }
}
