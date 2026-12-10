package vn.yourhrm.saas.internal.web.golive;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.golive.AdjustmentService;
import vn.yourhrm.saas.internal.application.golive.AdjustmentService.BatchRequest;
import vn.yourhrm.saas.internal.application.golive.AdjustmentService.BatchView;
import vn.yourhrm.saas.internal.application.golive.AdjustmentService.DecisionRequest;
import vn.yourhrm.saas.internal.application.golive.ComparisonService;
import vn.yourhrm.saas.internal.application.golive.ComparisonService.ComparisonView;
import vn.yourhrm.saas.internal.application.golive.GoLiveService;
import vn.yourhrm.saas.internal.application.golive.GoLiveService.ControlTotalRequest;
import vn.yourhrm.saas.internal.application.golive.GoLiveService.Dashboard;
import vn.yourhrm.saas.internal.application.golive.GoLiveService.NoteRequest;
import vn.yourhrm.saas.internal.application.golive.GoLiveService.PlanRequest;
import vn.yourhrm.saas.internal.application.golive.GoLiveService.PlanView;
import vn.yourhrm.saas.internal.application.golive.GoLiveService.Report;
import vn.yourhrm.saas.internal.application.golive.GoLiveService.RunView;
import vn.yourhrm.saas.internal.application.golive.GoLiveService.TemplateView;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore.ControlTotal;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The go-live onboarding programme (EP-SAAS-09, US-SAAS-059..070): template catalogue, cut-over plans and dashboard,
 * control totals, reconciliation and its two-person sign-off, adjustment batches after the lock, and the one-month
 * payroll comparison. The uploads themselves go to Core's import engine ({@code /api/v1/core/imports}). Legal-entity
 * scope is checked in the services.
 */
@RestController
@RequestMapping("/api/v1/saas/golive")
class GoLiveController {

    record SignRequest(String role) {
    }

    private final GoLiveService golive;
    private final AdjustmentService adjustments;
    private final ComparisonService comparison;

    GoLiveController(GoLiveService golive, AdjustmentService adjustments, ComparisonService comparison) {
        this.golive = golive;
        this.adjustments = adjustments;
        this.comparison = comparison;
    }

    @GetMapping("/catalogue")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public List<TemplateView> catalogue(@RequestParam(required = false) UUID legalEntityId) {
        return golive.catalogue(legalEntityId);
    }

    @GetMapping("/plans")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public List<PlanView> plans() {
        return golive.plans();
    }

    @PostMapping("/plans")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.GOLIVE_UPDATE)
    public PlanView create(@RequestBody PlanRequest r) {
        return golive.create(r);
    }

    @GetMapping("/plans/{id}")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public PlanView plan(@PathVariable UUID id) {
        return golive.plan(id);
    }

    @PutMapping("/plans/{id}")
    @RequiresPermission(SaasPermissions.GOLIVE_UPDATE)
    public PlanView update(@PathVariable UUID id, @RequestBody PlanRequest r) {
        return golive.update(id, r);
    }

    @GetMapping("/plans/{id}/dashboard")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public Dashboard dashboard(@PathVariable UUID id) {
        return golive.dashboard(id);
    }

    @GetMapping("/plans/{id}/control-totals")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public List<ControlTotal> controlTotals(@PathVariable UUID id) {
        return golive.controlTotals(id);
    }

    @PutMapping("/plans/{id}/control-totals")
    @RequiresPermission(SaasPermissions.GOLIVE_UPDATE)
    public List<ControlTotal> putControlTotals(@PathVariable UUID id, @RequestBody List<ControlTotalRequest> totals) {
        return golive.putControlTotals(id, totals);
    }

    @GetMapping("/plans/{id}/reconciliation")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public Report reconciliation(@PathVariable UUID id) {
        return golive.report(id);
    }

    @PostMapping("/plans/{id}/reconciliation/explanations")
    @RequiresPermission(SaasPermissions.GOLIVE_UPDATE)
    public Report explain(@PathVariable UUID id, @RequestBody NoteRequest r) {
        return golive.explain(id, r);
    }

    @GetMapping("/plans/{id}/reconciliation-runs")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public List<RunView> runs(@PathVariable UUID id) {
        return golive.runs(id);
    }

    @PostMapping("/plans/{id}/reconciliation-runs")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.GOLIVE_UPDATE)
    public RunView freeze(@PathVariable UUID id) {
        return golive.freeze(id);
    }

    @GetMapping("/plans/{id}/reconciliation-runs/{runId}")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public RunView run(@PathVariable UUID id, @PathVariable UUID runId) {
        return golive.run(id, runId);
    }

    @PostMapping("/plans/{id}/reconciliation-runs/{runId}/sign")
    @RequiresPermission(SaasPermissions.GOLIVE_SIGNOFF)
    public RunView sign(@PathVariable UUID id, @PathVariable UUID runId, @RequestBody SignRequest r) {
        return golive.sign(id, runId, r == null ? null : r.role());
    }

    @GetMapping("/plans/{id}/adjustments")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public List<BatchView> adjustments(@PathVariable UUID id) {
        return adjustments.list(id);
    }

    @PostMapping("/plans/{id}/adjustments")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.GOLIVE_UPDATE)
    public BatchView createAdjustment(@PathVariable UUID id, @RequestBody BatchRequest r) {
        return adjustments.create(id, r);
    }

    @GetMapping("/plans/{id}/adjustments/{batchId}")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public BatchView adjustment(@PathVariable UUID id, @PathVariable UUID batchId) {
        return adjustments.get(id, batchId);
    }

    @PostMapping("/plans/{id}/adjustments/{batchId}/submit")
    @RequiresPermission(SaasPermissions.GOLIVE_UPDATE)
    public BatchView submitAdjustment(@PathVariable UUID id, @PathVariable UUID batchId) {
        return adjustments.submit(id, batchId);
    }

    @PostMapping("/plans/{id}/adjustments/{batchId}/decision")
    @RequiresPermission(SaasPermissions.GOLIVE_ADJUSTMENT_APPROVE)
    public BatchView decideAdjustment(@PathVariable UUID id, @PathVariable UUID batchId,
            @RequestBody DecisionRequest r) {
        return adjustments.decide(id, batchId, r);
    }

    @GetMapping("/plans/{id}/comparison/{runId}")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public ComparisonView comparison(@PathVariable UUID id, @PathVariable UUID runId) {
        return comparison.compare(id, runId);
    }

    @PostMapping("/plans/{id}/comparison/{runId}/notes")
    @RequiresPermission(SaasPermissions.GOLIVE_UPDATE)
    public ComparisonView comparisonNote(@PathVariable UUID id, @PathVariable UUID runId,
            @RequestBody ComparisonService.NoteRequest r) {
        return comparison.note(id, runId, r);
    }

    @GetMapping("/plans/{id}/comparison/{runId}/export")
    @RequiresPermission(SaasPermissions.GOLIVE_VIEW)
    public ResponseEntity<byte[]> comparisonExport(@PathVariable UUID id, @PathVariable UUID runId) {
        return ResponseEntity.ok().contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"comparison-" + runId + ".csv\"")
                .body(comparison.csv(id, runId));
    }
}
