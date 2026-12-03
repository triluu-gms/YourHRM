package vn.yourhrm.payroll.internal.web.pit;

import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.PitFinalisationService;
import vn.yourhrm.payroll.internal.application.pit.PitFinalisationService.AdjustmentRequest;
import vn.yourhrm.payroll.internal.application.pit.PitFinalisationService.FinalisationView;
import vn.yourhrm.payroll.internal.application.pit.PitFinalisationService.LineView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Year-end PIT recalculation of authorised employees (US-PAY-080): calculate, review, approve, settle adjustments. */
@RestController
@RequestMapping("/api/v1/payroll/pit/finalisations")
class PitFinalisationController {

    private final PitFinalisationService finalisations;

    PitFinalisationController(PitFinalisationService finalisations) {
        this.finalisations = finalisations;
    }

    @PostMapping("/calculate")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public FinalisationView calculate(@RequestParam UUID legalEntityId, @RequestParam int taxYear) {
        return finalisations.calculate(legalEntityId, taxYear);
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public FinalisationView current(@RequestParam UUID legalEntityId, @RequestParam int taxYear) {
        return finalisations.current(legalEntityId, taxYear);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public FinalisationView get(@PathVariable UUID id) {
        return finalisations.get(id);
    }

    @PostMapping("/{id}/approve")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public FinalisationView approve(@PathVariable UUID id) {
        return finalisations.approve(id);
    }

    @PostMapping("/{id}/cancel")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public FinalisationView cancel(@PathVariable UUID id) {
        return finalisations.cancel(id);
    }

    @PostMapping("/lines/{lineId}/adjustment")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public LineView adjust(@PathVariable UUID lineId, @RequestBody AdjustmentRequest r) {
        return finalisations.adjust(lineId, r);
    }
}
