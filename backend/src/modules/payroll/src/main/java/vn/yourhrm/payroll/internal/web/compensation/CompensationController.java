package vn.yourhrm.payroll.internal.web.compensation;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService;
import vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService.BandInput;
import vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService.BandView;
import vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService.ResolvedStep;
import vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService.ScaleInput;
import vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService.ScaleView;
import vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService.StepInput;
import vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService.StepView;
import vn.yourhrm.payroll.internal.application.compensation.CompensationQueryService;
import vn.yourhrm.payroll.internal.application.compensation.CompensationQueryService.AllowanceComponent;
import vn.yourhrm.payroll.internal.application.compensation.CompensationQueryService.PayBand;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The compensation catalogue (BRD 04 §4.1 BR-PAY-007; US-PAY-015/016; IF-PAY-P-01/P-02): pay scales and their
 * effective-dated steps, grade bands, and the read API other modules use (contract allowances, step amounts, bands).
 * Always on (R2-18). Dates ISO; end dates exclusive.
 */
@Baseline("baseline.pay.scales_bands")
@RestController
@RequestMapping("/api/v1/payroll")
class CompensationController {

    private final CompensationCatalogueService catalogue;
    private final CompensationQueryService query;

    CompensationController(CompensationCatalogueService catalogue, CompensationQueryService query) {
        this.catalogue = catalogue;
        this.query = query;
    }

    record ScaleRequest(String code, String name, UUID legalEntityId, String scaleType, String baseParamKey,
            java.math.BigDecimal baseAmount, String registeredRef, String status, Integer version) {

        ScaleInput toInput() {
            return new ScaleInput(code, name, legalEntityId, scaleType, baseParamKey, baseAmount, registeredRef);
        }
    }

    // ------------------------------------------------------------------------------------------- pay scales

    @GetMapping("/pay-scales")
    @RequiresPermission(PayrollPermissions.COMPENSATION_VIEW)
    public List<ScaleView> scales(@RequestParam(required = false) String status) {
        return catalogue.scales(status);
    }

    @GetMapping("/pay-scales/{id}")
    @RequiresPermission(PayrollPermissions.COMPENSATION_VIEW)
    public ScaleView scale(@PathVariable UUID id) {
        return catalogue.scale(id);
    }

    @PostMapping("/pay-scales")
    @RequiresPermission(PayrollPermissions.COMPENSATION_UPDATE)
    public ResponseEntity<ScaleView> createScale(@RequestBody ScaleRequest req) {
        ScaleView v = catalogue.createScale(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/pay-scales/" + v.id())).body(v);
    }

    @PutMapping("/pay-scales/{id}")
    @RequiresPermission(PayrollPermissions.COMPENSATION_UPDATE)
    public ScaleView updateScale(@PathVariable UUID id, @RequestBody ScaleRequest req) {
        return catalogue.updateScale(id, req.toInput(), req.status(), req.version());
    }

    /** Every step value, or those in force on {@code asOf}. */
    @GetMapping("/pay-scales/{id}/steps")
    @RequiresPermission(PayrollPermissions.COMPENSATION_VIEW)
    public List<StepView> steps(@PathVariable UUID id,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return catalogue.steps(id, asOf);
    }

    @PostMapping("/pay-scales/{id}/steps")
    @RequiresPermission(PayrollPermissions.COMPENSATION_UPDATE)
    public ResponseEntity<StepView> addStep(@PathVariable UUID id, @RequestBody StepInput req) {
        StepView v = catalogue.addStep(id, req);
        return ResponseEntity.created(URI.create("/api/v1/payroll/pay-scales/" + id + "/steps/" + v.id())).body(v);
    }

    // ------------------------------------------------------------------------------------------- grade bands

    @GetMapping("/grade-bands")
    @RequiresPermission(PayrollPermissions.COMPENSATION_VIEW)
    public List<BandView> bands(@RequestParam(required = false) UUID gradeId) {
        return catalogue.bands(gradeId);
    }

    @PostMapping("/grade-bands")
    @RequiresPermission(PayrollPermissions.COMPENSATION_UPDATE)
    public ResponseEntity<BandView> addBand(@RequestBody BandInput req) {
        BandView v = catalogue.addBand(req);
        return ResponseEntity.created(URI.create("/api/v1/payroll/grade-bands/" + v.id())).body(v);
    }

    // ------------------------------------------------------------------------------------------- read API

    /** IF-PAY-P-01: the contract allowances People salary records may name on {@code asOf}. */
    @GetMapping("/compensation-catalogue/allowance-components")
    @RequiresPermission(PayrollPermissions.COMPENSATION_VIEW)
    public List<AllowanceComponent> allowances(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return query.allowanceComponents(asOf);
    }

    /** IF-PAY-P-02: a step's amount on {@code asOf} (coefficient × base for COEFFICIENT scales). */
    @GetMapping("/compensation-catalogue/pay-scale-step")
    @RequiresPermission(PayrollPermissions.COMPENSATION_VIEW)
    public ResolvedStep step(@RequestParam String payScaleCode, @RequestParam String stepCode,
            @RequestParam(required = false) UUID gradeId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return catalogue.resolveStep(payScaleCode, stepCode, gradeId, asOf)
                .orElseThrow(() -> ApiException.notFound("pay scale step", payScaleCode + "/" + stepCode));
    }

    /** IF-PAY-P-02: the band of a scale step, else of the grade (the legal entity's own, else tenant-wide). */
    @GetMapping("/compensation-catalogue/band")
    @RequiresPermission(PayrollPermissions.COMPENSATION_VIEW)
    public PayBand band(@RequestParam(required = false) String payScaleCode,
            @RequestParam(required = false) String stepCode, @RequestParam(required = false) UUID gradeId,
            @RequestParam(required = false) UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return query.band(payScaleCode, stepCode, gradeId, legalEntityId, asOf)
                .orElseThrow(() -> ApiException.notFound("pay band", gradeId));
    }
}
