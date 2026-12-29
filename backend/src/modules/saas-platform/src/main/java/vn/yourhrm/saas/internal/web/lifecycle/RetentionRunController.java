package vn.yourhrm.saas.internal.web.lifecycle;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.lifecycle.RetentionJobService;
import vn.yourhrm.saas.internal.application.lifecycle.RetentionJobService.RunView;
import vn.yourhrm.saas.internal.infra.lifecycle.RetentionRunStore.Run;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** The DPO's view of the retention job (BR-SAAS-082): runs with their report per category, and a manual run. */
@RestController
@RequestMapping("/api/v1/saas/privacy/retention-runs")
class RetentionRunController {

    record RunRequest(Boolean dryRun) {
    }

    private final RetentionJobService retention;

    RetentionRunController(RetentionJobService retention) {
        this.retention = retention;
    }

    @GetMapping
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public List<Run> runs(@RequestParam(required = false) Integer limit) {
        return retention.runs(limit);
    }

    @GetMapping("/{id}")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public RunView run(@PathVariable UUID id) {
        return retention.view(id);
    }

    /** Dry run unless {@code dryRun} is false (refused while applying is not enabled). */
    @BlockedDuringImpersonation("ERASURE")
    @PostMapping
    @RequiresPermission(SaasPermissions.RETENTION_RUN)
    public RunView start(@RequestBody(required = false) RunRequest body) {
        return retention.runManually(body == null || body.dryRun() == null || body.dryRun());
    }
}
