package vn.yourhrm.core.internal.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.RoleAssignmentService;
import vn.yourhrm.core.internal.application.RoleAssignmentService.AssignmentView;
import vn.yourhrm.core.internal.application.RoleAssignmentService.GrantCommand;
import vn.yourhrm.core.internal.application.RoleGrantService;
import vn.yourhrm.core.internal.application.RoleGrantService.GrantOutcome;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.core.internal.domain.authz.ScopeRule;
import vn.yourhrm.shared.auth.api.ScopeType;
import vn.yourhrm.shared.common.error.ApiException;

/** Role assignments with data scope and validity per user (US-CORE-035). */
@RestController
@RequestMapping("/api/v1/core/users/{userId}/role-assignments")
class RoleAssignmentController {

    private final RoleAssignmentService assignments;
    private final RoleGrantService grants;

    RoleAssignmentController(RoleAssignmentService assignments, RoleGrantService grants) {
        this.assignments = assignments;
        this.grants = grants;
    }

    /**
     * @param validTo exclusive end date ({@code [validFrom, validTo)}); {@code null} = open-ended
     * @param reason  required when the role is privileged and needs approval (BR-CORE-036)
     */
    record GrantRequest(@NotNull UUID roleId, @NotNull ScopeType scopeType, Set<UUID> scopeIds,
            Boolean includeSubtree, LocalDate validFrom, LocalDate validTo, String reason, ScopeRuleBody scopeRule) {
    }

    /** BR-CORE-032 (P2C Dev1): the rule of a CUSTOM_RULE scope. */
    record ScopeRuleBody(Set<String> employeeCategoryCodes, UUID gradeStructureId, Integer gradeMinRank,
            Integer gradeMaxRank) {

        static ScopeRule toRule(ScopeRuleBody b) {
            if (b == null) {
                return null;
            }
            try {
                return new ScopeRule(b.employeeCategoryCodes(), b.gradeStructureId(), b.gradeMinRank(),
                        b.gradeMaxRank());
            } catch (IllegalArgumentException e) {
                throw ApiException.unprocessable("invalid-scope-rule", e.getMessage());
            }
        }
    }

    @GetMapping
    @RequiresPermission(value = CorePermissions.ROLE_ASSIGNMENT_VIEW, tenantWide = true)
    public List<AssignmentView> list(@PathVariable UUID userId,
            @RequestParam(name = "includeHistory", defaultValue = "false") boolean includeHistory) {
        return assignments.list(userId, includeHistory);
    }

    @PostMapping
    @RequiresPermission(value = CorePermissions.ROLE_ASSIGNMENT_CREATE, tenantWide = true)
    public ResponseEntity<Object> grant(@PathVariable UUID userId, @Valid @RequestBody GrantRequest req) {
        GrantOutcome out = grants.grantOrRequest(userId, new GrantCommand(req.roleId(), req.scopeType(),
                req.scopeIds(), req.includeSubtree(), req.validFrom(), req.validTo(),
                ScopeRuleBody.toRule(req.scopeRule())), req.reason());
        if (out.request() != null) {
            // BR-CORE-036: a privileged role waits for approval; 202 with the grant request
            return ResponseEntity.accepted()
                    .location(URI.create("/api/v1/core/role-grant-requests/" + out.request().id()))
                    .body(out.request());
        }
        AssignmentView v = out.assignment();
        return ResponseEntity.created(URI.create("/api/v1/core/users/" + userId + "/role-assignments/" + v.id()))
                .body(v);
    }

    @DeleteMapping("/{assignmentId}")
    @RequiresPermission(value = CorePermissions.ROLE_ASSIGNMENT_DELETE, tenantWide = true)
    public ResponseEntity<Void> revoke(@PathVariable UUID userId, @PathVariable UUID assignmentId) {
        assignments.revoke(userId, assignmentId);
        return ResponseEntity.noContent().build();
    }
}
