package vn.yourhrm.payroll.internal.web.pit;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.FinalisationAuthService;
import vn.yourhrm.payroll.internal.application.pit.FinalisationAuthService.AuthView;
import vn.yourhrm.payroll.internal.application.pit.FinalisationAuthService.DecisionRequest;
import vn.yourhrm.payroll.internal.application.pit.FinalisationAuthService.Evaluation;
import vn.yourhrm.payroll.internal.application.pit.FinalisationAuthService.OverrideRequest;
import vn.yourhrm.payroll.internal.web.EssStepUp;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * PIT finalisation eligibility and authorisation (US-PAY-079): C&amp;B evaluates, lists, records paper decisions,
 * withdraws and overrides; the employee sees their own eligibility and authorises on ESS (SELF scope).
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/pit")
class FinalisationAuthController {

    private final FinalisationAuthService auths;
    private final EssStepUp stepUp;

    FinalisationAuthController(FinalisationAuthService auths, EssStepUp stepUp) {
        this.auths = auths;
        this.stepUp = stepUp;
    }

    @PostMapping("/finalisation-authorisations/evaluate")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public Evaluation evaluate(@RequestParam UUID legalEntityId, @RequestParam int taxYear,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return auths.evaluate(legalEntityId, taxYear, asOf);
    }

    @GetMapping("/finalisation-authorisations")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public List<AuthView> list(@RequestParam UUID legalEntityId, @RequestParam int taxYear,
            @RequestParam(required = false) String status) {
        return auths.list(legalEntityId, taxYear, status);
    }

    /** C&amp;B records the employee's paper authorisation or refusal. */
    @PostMapping("/finalisation-authorisations")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public AuthView decide(@RequestBody DecisionRequest r) {
        return auths.decide(r, false, null);
    }

    @PostMapping("/finalisation-authorisations/{id}/withdraw")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public AuthView withdraw(@PathVariable UUID id) {
        return auths.withdraw(id);
    }

    @PostMapping("/finalisation-authorisations/{id}/override")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public AuthView override(@PathVariable UUID id, @RequestBody OverrideRequest r) {
        return auths.override(id, r);
    }

    /** ESS: the employee's own eligibility (with reasons) and authorisation status of the tax year. */
    @GetMapping("/ess/finalisation-authorisation")
    @RequiresPermission(PayrollPermissions.PIT_SELF)
    public AuthView mine(@RequestParam UUID employmentId, @RequestParam int taxYear) {
        return auths.mine(employmentId, taxYear);
    }

    /**
     * ESS: authorise (with the other-income declaration) or decline. Authorising needs a step-up authenticated session:
     * the evidence is read from the validated token (403 {@code step-up-required} otherwise).
     */
    @PostMapping("/ess/finalisation-authorisation")
    @RequiresPermission(PayrollPermissions.PIT_SUBMIT_SELF)
    public AuthView decideOwn(@RequestBody DecisionRequest r) {
        String evidence = FinalisationAuthService.AUTHORISE.equalsIgnoreCase(
                r.decision() == null ? "" : r.decision().strip()) ? stepUp.require() : null;
        return auths.decide(r, true, evidence);
    }

    @PostMapping("/ess/finalisation-authorisation/withdraw")
    @RequiresPermission(PayrollPermissions.PIT_SUBMIT_SELF)
    public AuthView withdrawOwn(@RequestParam UUID employmentId, @RequestParam int taxYear) {
        return auths.withdrawOwn(employmentId, taxYear);
    }
}
