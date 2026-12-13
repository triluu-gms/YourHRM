package vn.yourhrm.payroll.internal.web.pit;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.PitCommitmentService;
import vn.yourhrm.payroll.internal.application.pit.PitCommitmentService.CommitmentRequest;
import vn.yourhrm.payroll.internal.application.pit.PitCommitmentService.CommitmentView;
import vn.yourhrm.payroll.internal.application.pit.TaxCodeCheckService;
import vn.yourhrm.payroll.internal.web.EssStepUp;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * 08/CK-TNCN commitments (US-PAY-076): submitted on ESS by the employee ({@code pay.pit.self}, SELF scope) or entered by
 * C&amp;B ({@code pay.pit.update}); the service decides which applies. Also the tax code check (US-PAY-074).
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/pit")
class PitCommitmentController {

    private final PitCommitmentService commitments;
    private final TaxCodeCheckService taxCodes;
    private final EssStepUp stepUp;

    PitCommitmentController(PitCommitmentService commitments, TaxCodeCheckService taxCodes, EssStepUp stepUp) {
        this.stepUp = stepUp;
        this.commitments = commitments;
        this.taxCodes = taxCodes;
    }

    @PostMapping("/commitments")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public CommitmentView submit(@RequestBody CommitmentRequest r) {
        return commitments.submit(r);
    }

    /**
     * ESS: the employee's own commitment (SELF scope is checked on the employment). The step-up evidence is kept when
     * the session is step-up authenticated; it is read from the validated token, never from the request body.
     */
    @PostMapping("/ess/commitments")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.PIT_SUBMIT_SELF)
    public CommitmentView submitSelf(@RequestBody CommitmentRequest r) {
        return commitments.submit(new CommitmentRequest("EMPLOYEE", r.employmentId(), null, r.taxYear(),
                r.estimatedIncome()), stepUp.optional());
    }

    @GetMapping("/ess/commitments")
    @RequiresPermission(PayrollPermissions.PIT_SELF)
    public List<CommitmentView> listSelf(@RequestParam UUID employmentId,
            @RequestParam(required = false) Integer taxYear) {
        return commitments.list(employmentId, null, taxYear);
    }

    @PostMapping("/commitments/{id}/revoke")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public CommitmentView revoke(@PathVariable UUID id) {
        return commitments.revoke(id);
    }

    @GetMapping("/commitments")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public List<CommitmentView> list(@RequestParam(required = false) UUID employmentId,
            @RequestParam(required = false) UUID casualPayeeId, @RequestParam(required = false) Integer taxYear) {
        return commitments.list(employmentId, casualPayeeId, taxYear);
    }

    @GetMapping("/tax-code-check")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public TaxCodeCheckService.Check taxCodeCheck(@RequestParam UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate month) {
        return taxCodes.check(legalEntityId, month);
    }
}
