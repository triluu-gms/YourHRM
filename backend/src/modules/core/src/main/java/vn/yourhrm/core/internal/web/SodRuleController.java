package vn.yourhrm.core.internal.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.SodService;
import vn.yourhrm.core.internal.application.SodService.GrantCheck;
import vn.yourhrm.core.internal.application.SodService.RuleCommand;
import vn.yourhrm.core.internal.application.SodService.RuleView;
import vn.yourhrm.core.internal.application.SodService.UserConflict;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Segregation-of-duties rules, the conflict report and a grant pre-check (BR-CORE-037). */
@RestController
@RequestMapping("/api/v1/core/sod-rules")
class SodRuleController {

    private final SodService sod;

    SodRuleController(SodService sod) {
        this.sod = sod;
    }

    record RuleRequest(String code, String name, String ruleType, String permissionA, String permissionB,
            String processTypeCode, String enforcement, String status, Integer version) {

        RuleCommand command() {
            return new RuleCommand(code, name, ruleType, permissionA, permissionB, processTypeCode, enforcement, status);
        }
    }

    record CheckRequest(@NotNull UUID userId, @NotNull UUID roleId, LocalDate validFrom, LocalDate validTo) {
    }

    @GetMapping
    @RequiresPermission(value = CorePermissions.SOD_RULE_VIEW, tenantWide = true)
    public List<RuleView> list() {
        return sod.list();
    }

    @GetMapping("/{id}")
    @RequiresPermission(value = CorePermissions.SOD_RULE_VIEW, tenantWide = true)
    public RuleView get(@PathVariable UUID id) {
        return sod.get(id);
    }

    @PostMapping
    @RequiresPermission(value = CorePermissions.SOD_RULE_MANAGE, tenantWide = true)
    public ResponseEntity<RuleView> create(@RequestBody RuleRequest req) {
        RuleView v = sod.create(req.command());
        return ResponseEntity.created(URI.create("/api/v1/core/sod-rules/" + v.id())).body(v);
    }

    @PutMapping("/{id}")
    @RequiresPermission(value = CorePermissions.SOD_RULE_MANAGE, tenantWide = true)
    public RuleView update(@PathVariable UUID id, @RequestBody RuleRequest req) {
        return sod.update(id, req.command(), req.version());
    }

    @DeleteMapping("/{id}")
    @RequiresPermission(value = CorePermissions.SOD_RULE_MANAGE, tenantWide = true)
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        sod.delete(id);
        return ResponseEntity.noContent().build();
    }

    /** Users whose current roles break an active PERMISSION_PAIR rule. */
    @GetMapping("/conflicts")
    @RequiresPermission(value = CorePermissions.SOD_RULE_VIEW, tenantWide = true)
    public List<UserConflict> conflicts() {
        return sod.conflicts();
    }

    /** What granting a role to a user would break, before granting it (UI pre-check). */
    @PostMapping("/check")
    @RequiresPermission(value = CorePermissions.ROLE_ASSIGNMENT_VIEW, tenantWide = true)
    public GrantCheck check(@Valid @RequestBody CheckRequest req) {
        return sod.checkGrant(req.userId(), req.roleId(), req.validFrom(), req.validTo());
    }
}
