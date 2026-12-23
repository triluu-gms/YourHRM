package vn.yourhrm.payroll.internal.web.fx;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.fx.FxService;
import vn.yourhrm.payroll.internal.application.fx.FxService.ConversionView;
import vn.yourhrm.payroll.internal.application.fx.FxService.PolicyInput;
import vn.yourhrm.payroll.internal.application.fx.FxService.PolicyView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Foreign-currency salaries (BR-PAY-013): the exchange-rate policies (Core rate type and date rule, per legal entity
 * or tenant-wide, {@code validTo} exclusive) and the rates a payroll run used per employment.
 */
@Entitled("module.pay")
@RestController
class FxPolicyController {

    record PolicyRequest(UUID legalEntityId, String rateType, String rateDateRule, LocalDate validFrom,
            LocalDate validTo, Integer version) {

        PolicyInput toInput() {
            return new PolicyInput(legalEntityId, rateType, rateDateRule, validFrom, validTo);
        }
    }

    private final FxService service;

    FxPolicyController(FxService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/payroll/fx-policies")
    @RequiresPermission(PayrollPermissions.FX_VIEW)
    public List<PolicyView> list() {
        return service.policies();
    }

    @PostMapping("/api/v1/payroll/fx-policies")
    @RequiresPermission(PayrollPermissions.FX_UPDATE)
    public ResponseEntity<PolicyView> create(@RequestBody PolicyRequest req) {
        PolicyView v = service.create(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/fx-policies/" + v.id())).body(v);
    }

    @PutMapping("/api/v1/payroll/fx-policies/{id}")
    @RequiresPermission(PayrollPermissions.FX_UPDATE)
    public PolicyView update(@PathVariable UUID id, @RequestBody PolicyRequest req) {
        if (req.version() == null) {
            throw ApiException.unprocessable("version-required", "The version read is required to change it");
        }
        return service.update(id, req.toInput(), req.version());
    }

    @DeleteMapping("/api/v1/payroll/fx-policies/{id}")
    @RequiresPermission(PayrollPermissions.FX_UPDATE)
    public ResponseEntity<Void> delete(@PathVariable UUID id, @RequestParam int version) {
        service.delete(id, version);
        return ResponseEntity.noContent().build();
    }

    /** The rates the run used for its foreign-currency salaries (rates only, no amounts). */
    @GetMapping("/api/v1/payroll/runs/{runId}/fx-conversions")
    @RequiresPermission(PayrollPermissions.FX_VIEW)
    public List<ConversionView> conversions(@PathVariable UUID runId) {
        return service.conversions(runId);
    }
}
