package vn.yourhrm.payroll.internal.web.component;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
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
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.ActivationResult;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.CatalogueEntry;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.ComponentInput;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.ComponentView;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.FlagsInput;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.HistoryEntry;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.VersionInput;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.VersionView;
import vn.yourhrm.payroll.internal.application.component.ConfigSnapshotService;
import vn.yourhrm.payroll.internal.application.component.ConfigSnapshotService.ConfigSnapshotView;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Pay component catalogue (BRD 04 §4.1: BR-PAY-001/002/004/012; US-PAY-009/010/011). Dates are ISO {@code yyyy-MM-dd};
 * version end dates are exclusive. Amounts are decimal numbers (VND), never floating point on the server. Versioning
 * (US-PAY-011): every change is a new version ({@code supersede}), the history and the catalogue as of a date are
 * readable, and the configuration a run would be bound to can be previewed with its hash ({@code config-snapshot}).
 */
@Baseline("baseline.pay.scales_bands")
@RestController
@RequestMapping("/api/v1/payroll/components")
class ComponentCatalogueController {

    private final ComponentCatalogueService service;
    private final ConfigSnapshotService snapshots;

    ComponentCatalogueController(ComponentCatalogueService service, ConfigSnapshotService snapshots) {
        this.service = service;
        this.snapshots = snapshots;
    }

    record SupersedeRequest(LocalDate validFrom) {
    }

    record ComponentRequest(@Size(max = 40) String code, @NotBlank @Size(max = 200) String nameVi,
            @Size(max = 200) String nameEn, @NotBlank String type, Boolean contractAllowance, String status,
            Integer version) {

        ComponentInput toInput() {
            return new ComponentInput(code, nameVi, nameEn, type, contractAllowance);
        }
    }

    record VersionedRequest(Integer version) {
    }

    record ActivateRequest(Integer version, Boolean closeOpenEnded) {
    }

    /**
     * A version as entered, with its BR-PAY-002 flags (US-PAY-010) in a nested {@code flags} object. Omitting
     * {@code flags}, or any value in it, takes the DDL default (TAXABLE, gross/net scope BOTH, every boolean false); a
     * PUT replaces the whole DRAFT, flags included.
     */
    record VersionRequest(@NotNull LocalDate validFrom, LocalDate validTo, @NotBlank String calcMethod,
            UUID formulaId, BigDecimal defaultAmount, @Size(max = 3) String currencyCode, String roundingMode,
            BigDecimal roundingUnit, @Size(max = 40) String payslipGroup, Integer displayOrder, Boolean showOnPayslip,
            @Valid FlagsRequest flags, Integer version) {

        VersionInput toInput() {
            return new VersionInput(validFrom, validTo, calcMethod, formulaId, defaultAmount, currencyCode,
                    roundingMode, roundingUnit, payslipGroup, displayOrder, showOnPayslip,
                    flags == null ? null : flags.toInput());
        }
    }

    /** The independent PIT / SI / KPCĐ / proration / gross-net / basis flags of a version (BR-PAY-002). */
    record FlagsRequest(String pitTreatment, String pitCapParamKey, BigDecimal pitCapAmount,
            String pitCapPeriod, Boolean siBasis, Boolean tuBasis, Boolean prorated, String prorationBasis,
            String nonProratedRule, BigDecimal nonProratedThresholdDays, String grossNetScope, Boolean netGuaranteed,
            Boolean thirteenthMonthBasis, Boolean leavePayBasis, Boolean severanceBasis, Boolean otRateBasis) {

        FlagsInput toInput() {
            return new FlagsInput(pitTreatment, pitCapParamKey, pitCapAmount, pitCapPeriod, siBasis, tuBasis,
                    prorated, prorationBasis, nonProratedRule, nonProratedThresholdDays, grossNetScope,
                    netGuaranteed, thirteenthMonthBasis, leavePayBasis, severanceBasis, otRateBasis);
        }
    }

    // ------------------------------------------------------------------------------------------- components

    @GetMapping
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public List<ComponentView> list(@RequestParam(required = false) String type,
            @RequestParam(required = false) String status) {
        return service.list(type, status);
    }

    /** The whole catalogue as of {@code date}: every component with its version in force that day (or none). */
    @GetMapping("/as-of")
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public List<CatalogueEntry> asOf(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return service.asOf(date);
    }

    /**
     * The compiled component configuration for {@code [from, to)} (or the single day {@code from}) with its SHA-256,
     * as a payroll run would be bound to it (BR-PAY-072). Read-only preview; nothing is stored.
     */
    @GetMapping("/config-snapshot")
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public ConfigSnapshotView configSnapshot(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return snapshots.build(from, to);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public ComponentView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public ResponseEntity<ComponentView> create(@Valid @RequestBody ComponentRequest req) {
        ComponentView v = service.create(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/components/" + v.id())).body(v);
    }

    @PutMapping("/{id}")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public ComponentView update(@PathVariable UUID id, @Valid @RequestBody ComponentRequest req) {
        return service.update(id, req.toInput(), req.status(), requireVersion(req.version()));
    }

    @PostMapping("/{id}/deactivate")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public ComponentView deactivate(@PathVariable UUID id, @RequestBody VersionedRequest req) {
        return service.setStatus(id, "INACTIVE", requireVersion(req.version()));
    }

    @PostMapping("/{id}/reactivate")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public ComponentView reactivate(@PathVariable UUID id, @RequestBody VersionedRequest req) {
        return service.setStatus(id, "ACTIVE", requireVersion(req.version()));
    }

    // ------------------------------------------------------------------------------------------- versions

    @GetMapping("/{id}/versions")
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public List<VersionView> versions(@PathVariable UUID id) {
        return service.versions(id);
    }

    /** Every version with its timeline neighbours, stamps and the submitted / approved runs that used it. */
    @GetMapping("/{id}/versions/history")
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public List<HistoryEntry> history(@PathVariable UUID id) {
        return service.history(id);
    }

    /** The ACTIVE version in force on {@code date}. */
    @GetMapping("/{id}/versions/in-force")
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public VersionView inForce(@PathVariable UUID id,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return service.inForce(id, date);
    }

    @GetMapping("/{id}/versions/{versionId}")
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public VersionView version(@PathVariable UUID id, @PathVariable UUID versionId) {
        return service.version(id, versionId);
    }

    @PostMapping("/{id}/versions")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public ResponseEntity<VersionView> createVersion(@PathVariable UUID id, @Valid @RequestBody VersionRequest req) {
        VersionView v = service.createVersion(id, req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/components/" + id + "/versions/" + v.id()))
                .body(v);
    }

    @PutMapping("/{id}/versions/{versionId}")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public VersionView updateVersion(@PathVariable UUID id, @PathVariable UUID versionId,
            @Valid @RequestBody VersionRequest req) {
        return service.updateVersion(id, versionId, req.toInput(), requireVersion(req.version()));
    }

    @DeleteMapping("/{id}/versions/{versionId}")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public ResponseEntity<Void> deleteVersion(@PathVariable UUID id, @PathVariable UUID versionId,
            @RequestParam(required = false) Integer version) {
        service.deleteVersion(id, versionId, requireVersion(version));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/versions/{versionId}/activate")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public ActivationResult activate(@PathVariable UUID id, @PathVariable UUID versionId,
            @RequestBody ActivateRequest req) {
        return service.activate(id, versionId, requireVersion(req.version()),
                Boolean.TRUE.equals(req.closeOpenEnded()));
    }

    /**
     * A DRAFT successor of an ACTIVE version from {@code validFrom}, with the same content, to be changed and then
     * activated with {@code closeOpenEnded}.
     */
    @PostMapping("/{id}/versions/{versionId}/supersede")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public ResponseEntity<VersionView> supersede(@PathVariable UUID id, @PathVariable UUID versionId,
            @RequestBody SupersedeRequest req) {
        VersionView v = service.supersede(id, versionId, req.validFrom());
        return ResponseEntity.created(URI.create("/api/v1/payroll/components/" + id + "/versions/" + v.id()))
                .body(v);
    }

    @PostMapping("/{id}/versions/{versionId}/retire")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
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
