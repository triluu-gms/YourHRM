package vn.yourhrm.saas.internal.web.lifecycle;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.lifecycle.SandboxService;
import vn.yourhrm.saas.internal.application.lifecycle.SandboxService.SandboxRequest;
import vn.yourhrm.saas.internal.infra.lifecycle.SandboxStore.SandboxRow;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** The Tenant Admin's sandboxes (BR-SAAS-031): request one (copy of the data, masked by default) and follow it. */
@RestController
@RequestMapping("/api/v1/saas/sandboxes")
class SandboxController {

    private final SandboxService sandboxes;

    SandboxController(SandboxService sandboxes) {
        this.sandboxes = sandboxes;
    }

    @GetMapping
    @RequiresPermission(SaasPermissions.SANDBOX_CREATE)
    public List<SandboxRow> list() {
        return sandboxes.mine();
    }

    // D-dev3-13: gets @BlockedDuringImpersonation once Dev3's annotation is merged (see the progress file).
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.SANDBOX_CREATE)
    public SandboxRow request(@RequestBody SandboxRequest body) {
        return sandboxes.request(body);
    }
}
