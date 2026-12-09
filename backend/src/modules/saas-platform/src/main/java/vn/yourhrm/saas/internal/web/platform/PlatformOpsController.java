package vn.yourhrm.saas.internal.web.platform;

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
import vn.yourhrm.saas.internal.application.identity.DedicatedRealmSyncService;
import vn.yourhrm.saas.internal.application.ops.JobOperationsService;
import vn.yourhrm.saas.internal.application.ops.JobOperationsService.Resolved;
import vn.yourhrm.saas.internal.application.ops.PlatformMaintenance;
import vn.yourhrm.saas.internal.application.ops.PlatformMaintenance.Report;
import vn.yourhrm.saas.internal.infra.ops.JobOpsStore.DeadJob;
import vn.yourhrm.saas.internal.infra.ops.JobOpsStore.QueueCount;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/**
 * Platform operations, operator back-office: job queue health, DEAD jobs, partition maintenance and the sync of the
 * dedicated tenants' identity realms on demand.
 */
@RestController
@RequestMapping("/api/v1/platform/ops")
class PlatformOpsController {

    record Reason(String reason) {
    }

    /** {@code tenantId}: only that tenant's realm; {@code force}: also realms already on the template. */
    record RealmSyncRequest(UUID tenantId, Boolean force) {
    }

    private final JobOperationsService jobs;
    private final PlatformMaintenance maintenance;
    private final DedicatedRealmSyncService realms;

    PlatformOpsController(JobOperationsService jobs, PlatformMaintenance maintenance,
            DedicatedRealmSyncService realms) {
        this.jobs = jobs;
        this.maintenance = maintenance;
        this.realms = realms;
    }

    @GetMapping("/jobs/summary")
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<QueueCount> summary() {
        return OperatorCall.call(jobs::summary);
    }

    @GetMapping("/jobs/dead")
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<DeadJob> dead(@RequestParam(required = false) String queue,
            @RequestParam(required = false) UUID tenantId, @RequestParam(required = false) Integer limit) {
        return OperatorCall.call(() -> jobs.dead(queue, tenantId, limit));
    }

    @PostMapping("/jobs/{tenantId}/{jobId}/replay")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Resolved replay(@PathVariable UUID tenantId, @PathVariable UUID jobId, @RequestBody Reason body) {
        return OperatorCall.call(() -> jobs.replay(tenantId, jobId, body == null ? null : body.reason()));
    }

    @PostMapping("/jobs/{tenantId}/{jobId}/discard")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Resolved discard(@PathVariable UUID tenantId, @PathVariable UUID jobId, @RequestBody Reason body) {
        return OperatorCall.call(() -> jobs.discard(tenantId, jobId, body == null ? null : body.reason()));
    }

    @PostMapping("/maintenance")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Report runMaintenance() {
        return OperatorCall.call(maintenance::run);
    }

    /** Dedicated tenants' identity realms against the shared realm (SP-8 decision c). */
    @GetMapping("/identity-realms")
    @RequiresPlatformRole(PLATFORM_OPS)
    public DedicatedRealmSyncService.Report identityRealms() {
        return OperatorCall.call(realms::status);
    }

    /** Syncs them now instead of waiting for the nightly run. */
    @PostMapping("/identity-realms/sync")
    @RequiresPlatformRole(PLATFORM_OPS)
    public DedicatedRealmSyncService.Report syncIdentityRealms(@RequestBody(required = false) RealmSyncRequest body) {
        return OperatorCall.call(() -> realms.sync(body == null ? null : body.tenantId(),
                body != null && Boolean.TRUE.equals(body.force())));
    }
}
