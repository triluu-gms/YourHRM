package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.toggle.FeatureToggleService;
import vn.yourhrm.saas.internal.application.toggle.FeatureToggleService.FlagChange;
import vn.yourhrm.saas.internal.application.toggle.FeatureToggleService.FlagView;
import vn.yourhrm.saas.internal.application.toggle.FeatureToggleService.TargetChange;
import vn.yourhrm.saas.internal.application.toggle.FeatureToggleService.TenantToggles;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/**
 * Feature flags and kill-switches (BR-SAAS-009): global / plan / ring / date / percentage scopes, tenant and
 * user-group rules, the kill-switch. Operators with PLATFORM_OPS; every change needs a reason and is audited.
 */
@RestController
@RequestMapping("/api/v1/platform/ops/flags")
class PlatformFeatureFlagsController {

    record KillRequest(Boolean killed, String reason) {
    }

    private final FeatureToggleService flags;

    PlatformFeatureFlagsController(FeatureToggleService flags) {
        this.flags = flags;
    }

    @GetMapping
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<FlagView> list() {
        return OperatorCall.call(flags::flags);
    }

    @GetMapping("/{key}")
    @RequiresPlatformRole(PLATFORM_OPS)
    public FlagView one(@PathVariable String key) {
        return OperatorCall.call(() -> flags.flag(key));
    }

    /** Create or change a flag ({@code key} in the body; {@code version} when it already has a row). */
    @PutMapping
    @RequiresPlatformRole(PLATFORM_OPS)
    public FlagView save(@RequestBody FlagChange body) {
        return OperatorCall.call(() -> flags.save(body));
    }

    /** D-dev3-02: drop the override of a configured toggle (the configuration applies again); reason required. */
    @DeleteMapping("/{key}")
    @RequiresPlatformRole(PLATFORM_OPS)
    public FlagView resetToConfig(@PathVariable String key, @RequestParam(required = false) String reason) {
        return OperatorCall.call(() -> flags.resetToConfig(key, reason));
    }

    @PostMapping("/{key}/kill-switch")
    @RequiresPlatformRole(PLATFORM_OPS)
    public FlagView kill(@PathVariable String key, @RequestBody KillRequest body) {
        return OperatorCall.call(() -> flags.kill(key, !Boolean.FALSE.equals(body.killed()), body.reason()));
    }

    @PutMapping("/{key}/tenants/{tenantId}")
    @RequiresPlatformRole(PLATFORM_OPS)
    public TenantToggles target(@PathVariable String key, @PathVariable UUID tenantId,
            @RequestBody TargetChange body) {
        return OperatorCall.call(() -> flags.setTarget(tenantId, key, body));
    }

    @DeleteMapping("/{key}/tenants/{tenantId}")
    @RequiresPlatformRole(PLATFORM_OPS)
    public TenantToggles removeTarget(@PathVariable String key, @PathVariable UUID tenantId,
            @RequestParam String reason) {
        return OperatorCall.call(() -> flags.removeTarget(tenantId, key, reason));
    }
}
