package vn.yourhrm.payroll.internal.web.lookup;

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
import vn.yourhrm.payroll.internal.application.lookup.LookupTableService;
import vn.yourhrm.payroll.internal.application.lookup.LookupTableService.PublishResult;
import vn.yourhrm.payroll.internal.application.lookup.LookupTableService.TableDetail;
import vn.yourhrm.payroll.internal.application.lookup.LookupTableService.TableInput;
import vn.yourhrm.payroll.internal.application.lookup.LookupTableService.TableView;
import vn.yourhrm.payroll.internal.application.lookup.LookupTableService.VersionInput;
import vn.yourhrm.payroll.internal.application.lookup.LookupTableService.VersionView;
import vn.yourhrm.payroll.internal.domain.lookup.LookupRules.RowInput;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Lookup tables of the formula engine (BR-PAY-005, US-PAY-004). KEYED tables are read with {@code LOOKUP}, BANDS
 * tables with {@code BRACKET}. Versions are effective-dated ({@code validTo} exclusive), {@code DRAFT -> PUBLISHED ->
 * RETIRED}; a published version's rows never change. Keys and values are sent as JSON strings (numbers written as text
 * stay exact); band bounds, rates and fixed amounts as decimal numbers.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/lookup-tables")
class LookupTableController {

    private final LookupTableService service;

    LookupTableController(LookupTableService service) {
        this.service = service;
    }

    record TableRequest(@Size(max = 40) String code, @NotBlank @Size(max = 200) String nameVi,
            @Size(max = 200) String nameEn, String kind, List<String> keyTypes, String valueType, String status,
            Integer version) {

        TableInput toInput() {
            return new TableInput(code, nameVi, nameEn, kind, keyTypes, valueType);
        }
    }

    /** A row: {@code keys} and {@code value} for KEYED tables, {@code from/to/rate/fixed} for BANDS tables. */
    record RowRequest(List<String> keys, String value, BigDecimal from, BigDecimal to, BigDecimal rate,
            BigDecimal fixed) {

        RowInput toInput() {
            return new RowInput(keys, value, from, to, rate, fixed);
        }
    }

    record VersionRequest(@NotNull LocalDate validFrom, LocalDate validTo, @Valid List<RowRequest> rows,
            UUID copyFromVersionId, Integer version) {

        VersionInput toInput() {
            return new VersionInput(validFrom, validTo,
                    rows == null ? null : rows.stream().map(RowRequest::toInput).toList(), copyFromVersionId);
        }
    }

    record VersionedRequest(Integer version) {
    }

    record PublishRequest(Integer version, Boolean closeOpenEnded) {
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.FORMULA_VIEW)
    public List<TableView> list(@RequestParam(required = false) String status) {
        return service.list(status);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.FORMULA_VIEW)
    public TableDetail get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.FORMULA_UPDATE)
    public ResponseEntity<TableView> create(@Valid @RequestBody TableRequest req) {
        TableView v = service.create(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/lookup-tables/" + v.id())).body(v);
    }

    @PutMapping("/{id}")
    @RequiresPermission(PayrollPermissions.FORMULA_UPDATE)
    public TableView update(@PathVariable UUID id, @Valid @RequestBody TableRequest req) {
        return service.update(id, req.toInput(), req.status(), requireVersion(req.version()));
    }

    /** The PUBLISHED version in force on {@code date}, with its rows. */
    @GetMapping("/{id}/in-force")
    @RequiresPermission(PayrollPermissions.FORMULA_VIEW)
    public VersionView inForce(@PathVariable UUID id,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return service.inForce(id, date);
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
        return ResponseEntity.created(URI.create("/api/v1/payroll/lookup-tables/" + id + "/versions/" + v.id()))
                .body(v);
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
