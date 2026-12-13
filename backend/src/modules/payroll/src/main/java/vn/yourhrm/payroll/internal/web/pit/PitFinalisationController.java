package vn.yourhrm.payroll.internal.web.pit;

import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
import vn.yourhrm.payroll.internal.application.pit.PitQttService;
import vn.yourhrm.payroll.internal.application.pit.PitQttService.ReturnView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Year-end PIT finalisation: recalculation of authorised employees (US-PAY-080: calculate, review, approve, settle
 * adjustments) and the 05/QTT-TNCN return with its annexes (US-PAY-081: indicators and 05/KK reconciliation, XML for
 * eTax, mark submitted; a calculation after export starts a supplementary finalisation).
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/pit/finalisations")
class PitFinalisationController {

    record Submission(String submissionRef) {
    }

    private final PitFinalisationService finalisations;
    private final PitQttService qtt;

    PitFinalisationController(PitFinalisationService finalisations, PitQttService qtt) {
        this.finalisations = finalisations;
        this.qtt = qtt;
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

    /** The 05/QTT-TNCN main-form indicators and the reconciliation with the year's 05/KK-TNCN returns. */
    @GetMapping("/{id}/return")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public ReturnView form(@PathVariable UUID id) {
        return qtt.form(id);
    }

    /** The 05/QTT-TNCN XML with annexes 05-1/05-2/05-3 (validated); the finalisation becomes EXPORTED. */
    @GetMapping("/{id}/xml")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public ResponseEntity<byte[]> xml(@PathVariable UUID id) {
        PitQttService.Export x = qtt.export(id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_XML)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + x.fileName() + "\"")
                .body(x.xml());
    }

    @PostMapping("/{id}/submitted")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public FinalisationView submitted(@PathVariable UUID id, @RequestBody(required = false) Submission s) {
        return qtt.submitted(id, s == null ? null : s.submissionRef());
    }
}
