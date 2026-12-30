package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.lifecycle.LegalHoldService;
import vn.yourhrm.saas.internal.application.lifecycle.LegalHoldService.HoldRequest;
import vn.yourhrm.saas.internal.application.lifecycle.LifecycleJobs;
import vn.yourhrm.saas.internal.application.lifecycle.OffboardingLifecycle;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportCoverage;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportService;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportService.Link;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportService.Passphrase;
import vn.yourhrm.saas.internal.application.lifecycle.TenantPurgeService;
import vn.yourhrm.saas.internal.application.lifecycle.TenantPurgeService.Footprint;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.ExportRow;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.Hold;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.PurgeRun;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.TenantDates;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/**
 * The tenant data lifecycle in the operator back-office (P8; BR-SAAS-018/019): full exports of every tenant (overdue
 * ones first) with link / passphrase hand-over, the contract retention, legal holds, the data footprint, the purge
 * with four eyes and its certificate, and a manual pass of the lifecycle jobs.
 */
@RestController
@RequestMapping("/api/v1/platform")
class PlatformDataLifecycleController {

    record Reason(String reason) {
    }

    record Ticket(String ticket) {
    }

    record Retention(Integer retentionDays) {
    }

    private final TenantExportService exports;
    private final TenantPurgeService purge;
    private final LegalHoldService holds;
    private final OffboardingLifecycle offboarding;
    private final LifecycleJobs jobs;
    private final TenantExportCoverage coverage;

    PlatformDataLifecycleController(TenantExportService exports, TenantPurgeService purge, LegalHoldService holds,
            OffboardingLifecycle offboarding, LifecycleJobs jobs, TenantExportCoverage coverage) {
        this.exports = exports;
        this.coverage = coverage;
        this.purge = purge;
        this.holds = holds;
        this.offboarding = offboarding;
        this.jobs = jobs;
    }

    // ------------------------------------------------------------------------------------ exports

    @GetMapping("/tenant-exports")
    @RequiresPlatformRole({PLATFORM_OPS, COMMERCIAL_ADMIN})
    public List<ExportRow> allExports(@RequestParam(required = false) String status,
            @RequestParam(required = false) Integer limit) {
        return OperatorCall.call(() -> exports.exports(null, status, limit));
    }

    /** BR-SAAS-018: which encrypted / pii:P3 columns the module contributors supply, which an export would omit. */
    @GetMapping("/tenant-exports/coverage")
    @RequiresPlatformRole({PLATFORM_OPS, COMMERCIAL_ADMIN})
    public TenantExportCoverage.Report exportCoverage() {
        return OperatorCall.call(coverage::report);
    }

    @GetMapping("/tenants/{tenantId}/exports")
    @RequiresPlatformRole({PLATFORM_OPS, COMMERCIAL_ADMIN})
    public List<ExportRow> exports(@PathVariable UUID tenantId) {
        return OperatorCall.call(() -> exports.exports(tenantId, null, null));
    }

    @PostMapping("/tenants/{tenantId}/exports")
    @RequiresPlatformRole(PLATFORM_OPS)
    public ExportRow requestExport(@PathVariable UUID tenantId, @RequestBody Reason body) {
        return OperatorCall.call(() -> exports.requestAsOperator(tenantId, body == null ? null : body.reason()));
    }

    @PostMapping("/tenants/{tenantId}/exports/{exportId}/link")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Link link(@PathVariable UUID tenantId, @PathVariable UUID exportId, @RequestBody Reason body) {
        String name = OperatorName.current();
        return OperatorCall.call(() -> exports.linkAsOperator(tenantId, exportId, body == null ? null : body.reason(),
                name));
    }

    @PostMapping("/tenants/{tenantId}/exports/{exportId}/passphrase")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Passphrase passphrase(@PathVariable UUID tenantId, @PathVariable UUID exportId, @RequestBody Reason body) {
        String name = OperatorName.current();
        return OperatorCall.call(() -> exports.passphraseAsOperator(tenantId, exportId,
                body == null ? null : body.reason(), name));
    }

    // ------------------------------------------------------------------------------------ retention / holds

    @PutMapping("/tenants/{tenantId}/retention")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public TenantDates retention(@PathVariable UUID tenantId, @RequestBody Retention body) {
        return OperatorCall.call(() -> offboarding.setRetentionDays(tenantId, body == null ? null
                : body.retentionDays()));
    }

    @GetMapping("/tenants/{tenantId}/legal-holds")
    @RequiresPlatformRole({PLATFORM_OPS, COMMERCIAL_ADMIN})
    public List<Hold> holds(@PathVariable UUID tenantId, @RequestParam(defaultValue = "false") boolean activeOnly) {
        return OperatorCall.call(() -> holds.holds(tenantId, activeOnly));
    }

    @PostMapping("/tenants/{tenantId}/legal-holds")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Hold placeHold(@PathVariable UUID tenantId, @RequestBody HoldRequest body) {
        return OperatorCall.call(() -> holds.placeAsOperator(tenantId, body));
    }

    @PostMapping("/tenants/{tenantId}/legal-holds/{holdId}/release")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Hold releaseHold(@PathVariable UUID tenantId, @PathVariable UUID holdId, @RequestBody Reason body) {
        return OperatorCall.call(() -> holds.releaseAsOperator(tenantId, holdId, body == null ? null : body.reason()));
    }

    // ------------------------------------------------------------------------------------ purge

    @GetMapping("/tenants/{tenantId}/data-footprint")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Footprint footprint(@PathVariable UUID tenantId) {
        return OperatorCall.call(() -> purge.footprint(tenantId));
    }

    @GetMapping("/purge-runs")
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<PurgeRun> allRuns() {
        return OperatorCall.call(() -> purge.runs(null));
    }

    @GetMapping("/tenants/{tenantId}/purge-runs")
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<PurgeRun> runs(@PathVariable UUID tenantId) {
        return OperatorCall.call(() -> purge.runs(tenantId));
    }

    @GetMapping("/tenants/{tenantId}/purge-runs/{runId}")
    @RequiresPlatformRole(PLATFORM_OPS)
    public PurgeRun run(@PathVariable UUID tenantId, @PathVariable UUID runId) {
        return OperatorCall.call(() -> purge.run(tenantId, runId));
    }

    @PostMapping("/tenants/{tenantId}/purge-runs")
    @RequiresPlatformRole(PLATFORM_OPS)
    public PurgeRun plan(@PathVariable UUID tenantId, @RequestBody Reason body) {
        return OperatorCall.call(() -> purge.plan(tenantId, body == null ? null : body.reason()));
    }

    @PostMapping("/tenants/{tenantId}/purge-runs/{runId}/approve")
    @RequiresPlatformRole(PLATFORM_OPS)
    public PurgeRun approve(@PathVariable UUID tenantId, @PathVariable UUID runId,
            @RequestBody(required = false) Ticket body) {
        return OperatorCall.call(() -> purge.approve(tenantId, runId, body == null ? null : body.ticket()));
    }

    @PostMapping("/tenants/{tenantId}/purge-runs/{runId}/cancel")
    @RequiresPlatformRole(PLATFORM_OPS)
    public PurgeRun cancel(@PathVariable UUID tenantId, @PathVariable UUID runId, @RequestBody Reason body) {
        return OperatorCall.call(() -> purge.cancel(tenantId, runId, body == null ? null : body.reason()));
    }

    // ------------------------------------------------------------------------------------ jobs

    /** One pass of the lifecycle jobs now (exports, expiry, retention windows, purges, retention job, reports). */
    @PostMapping("/ops/lifecycle/run")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Map<String, Integer> runJobs() {
        return OperatorCall.call(jobs::runAll);
    }
}
