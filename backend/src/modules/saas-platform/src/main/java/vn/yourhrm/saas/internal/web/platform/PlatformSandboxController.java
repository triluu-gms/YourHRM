package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.lifecycle.SandboxService;
import vn.yourhrm.saas.internal.infra.lifecycle.SandboxStore.SandboxRow;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Tenant sandboxes in the operator back-office (BR-SAAS-031): every request and its copy report; end one now. */
@RestController
@RequestMapping("/api/v1/platform/sandboxes")
class PlatformSandboxController {

    record Reason(String reason) {
    }

    private final SandboxService sandboxes;

    PlatformSandboxController(SandboxService sandboxes) {
        this.sandboxes = sandboxes;
    }

    @GetMapping
    @RequiresPlatformRole({PLATFORM_OPS, COMMERCIAL_ADMIN})
    public List<SandboxRow> list(@RequestParam(required = false) UUID tenantId,
            @RequestParam(required = false) Integer limit) {
        return OperatorCall.call(() -> sandboxes.all(tenantId, limit));
    }

    @PostMapping("/{tenantId}/{id}/end")
    @RequiresPlatformRole(PLATFORM_OPS)
    public SandboxRow end(@PathVariable UUID tenantId, @PathVariable UUID id, @RequestBody Reason body) {
        return OperatorCall.call(() -> sandboxes.expireNow(tenantId, id, body == null ? null : body.reason()));
    }
}
