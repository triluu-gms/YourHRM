package vn.yourhrm.payroll.internal.web.formula;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.formula.FormulaAuthoringService;
import vn.yourhrm.payroll.internal.application.formula.FormulaAuthoringService.Catalogue;
import vn.yourhrm.payroll.internal.application.formula.FormulaService;
import vn.yourhrm.payroll.internal.application.formula.FormulaService.FormulaDetail;
import vn.yourhrm.payroll.internal.application.formula.FormulaService.FormulaInput;
import vn.yourhrm.payroll.internal.application.formula.FormulaService.FormulaView;
import vn.yourhrm.payroll.internal.application.formula.FormulaService.PublishResult;
import vn.yourhrm.payroll.internal.application.formula.FormulaService.Validation;
import vn.yourhrm.payroll.internal.application.formula.FormulaService.VersionInput;
import vn.yourhrm.payroll.internal.application.formula.FormulaService.VersionView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Formulas (YFL, BR-PAY-005, ADR-0008): formulas, their effective-dated versions ({@code validTo} exclusive) and
 * the check of a text. A DRAFT can be saved with errors and lists them ({@code diagnostics}); publishing compiles it
 * and refuses unknown references, type errors and circular component dependencies. Number format in formulas: '.'
 * decimals and ',' between arguments (P9-02).
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/formulas")
class FormulaController {

    private final FormulaService service;
    private final FormulaAuthoringService authoring;

    FormulaController(FormulaService service, FormulaAuthoringService authoring) {
        this.service = service;
        this.authoring = authoring;
    }

    /**
     * Everything a formula may reference on {@code asOf}, for autocomplete (US-PAY-007): functions with signatures and
     * vi/en help, component codes, legal parameter keys, T&amp;A categories, employee attributes, YTD codes and tables.
     * {@code prefix} filters by the start of a name or code, case-insensitive.
     */
    @GetMapping("/catalogue")
    @RequiresPermission(PayrollPermissions.FORMULA_VIEW)
    public Catalogue catalogue(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(required = false) String prefix) {
        return authoring.catalogue(asOf, prefix);
    }

    record FormulaRequest(@Size(max = 40) String code, @NotBlank @Size(max = 200) String name, String resultType,
            String status, Integer version) {

        FormulaInput toInput() {
            return new FormulaInput(code, name, resultType);
        }
    }

    record VersionRequest(@NotNull LocalDate validFrom, LocalDate validTo, @NotBlank String expression,
            Integer version) {

        VersionInput toInput() {
            return new VersionInput(validFrom, validTo, expression);
        }
    }

    record ValidateRequest(@NotBlank String expression, String resultType, @NotNull LocalDate asOf) {
    }

    record VersionedRequest(Integer version) {
    }

    record PublishRequest(Integer version, Boolean closeOpenEnded) {
    }

    /** Checks a text without saving it: type, dependencies and positioned vi/en errors (US-PAY-007). */
    @PostMapping("/validate")
    @RequiresPermission(PayrollPermissions.FORMULA_VIEW)
    public Validation validate(@Valid @RequestBody ValidateRequest req) {
        return service.validate(req.expression(), req.resultType(), req.asOf());
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.FORMULA_VIEW)
    public List<FormulaView> list(@RequestParam(required = false) String status) {
        return service.list(status);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.FORMULA_VIEW)
    public FormulaDetail get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.FORMULA_UPDATE)
    public ResponseEntity<FormulaView> create(@Valid @RequestBody FormulaRequest req) {
        FormulaView v = service.create(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/formulas/" + v.id())).body(v);
    }

    @PutMapping("/{id}")
    @RequiresPermission(PayrollPermissions.FORMULA_UPDATE)
    public FormulaView update(@PathVariable UUID id, @Valid @RequestBody FormulaRequest req) {
        return service.update(id, req.toInput(), req.status(), requireVersion(req.version()));
    }

    @GetMapping("/{id}/versions/{versionId}")
    @RequiresPermission(PayrollPermissions.FORMULA_VIEW)
    public VersionView version(@PathVariable UUID id, @PathVariable UUID versionId) {
        return service.version(id, versionId);
    }

    @PostMapping("/{id}/versions")
    @RequiresPermission(PayrollPermissions.FORMULA_UPDATE)
    public ResponseEntity<VersionView> createVersion(@PathVariable UUID id, @Valid @RequestBody VersionRequest req) {
        VersionView v = service.createVersion(id, req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/formulas/" + id + "/versions/" + v.id())).body(v);
    }

    @PutMapping("/{id}/versions/{versionId}")
    @RequiresPermission(PayrollPermissions.FORMULA_UPDATE)
    public VersionView updateVersion(@PathVariable UUID id, @PathVariable UUID versionId,
            @Valid @RequestBody VersionRequest req) {
        return service.updateVersion(id, versionId, req.toInput(), requireVersion(req.version()));
    }

    @DeleteMapping("/{id}/versions/{versionId}")
    @RequiresPermission(PayrollPermissions.FORMULA_UPDATE)
    public ResponseEntity<Void> deleteVersion(@PathVariable UUID id, @PathVariable UUID versionId,
            @RequestParam int version) {
        service.deleteVersion(id, versionId, version);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/versions/{versionId}/publish")
    @RequiresPermission(PayrollPermissions.FORMULA_UPDATE)
    public PublishResult publish(@PathVariable UUID id, @PathVariable UUID versionId,
            @RequestBody PublishRequest req) {
        return service.publish(id, versionId, requireVersion(req.version()),
                Boolean.TRUE.equals(req.closeOpenEnded()));
    }

    @PostMapping("/{id}/versions/{versionId}/retire")
    @RequiresPermission(PayrollPermissions.FORMULA_UPDATE)
    public VersionView retire(@PathVariable UUID id, @PathVariable UUID versionId,
            @RequestBody VersionedRequest req) {
        return service.retire(id, versionId, requireVersion(req.version()));
    }

    private static int requireVersion(Integer version) {
        if (version == null) {
            throw ApiException.unprocessable("version-required", "The version read is required to change it");
        }
        return version;
    }
}
