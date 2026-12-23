package vn.yourhrm.payroll.internal.web.formula;

import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.formula.FormulaIdeService;
import vn.yourhrm.payroll.internal.application.formula.FormulaIdeService.CompareView;
import vn.yourhrm.payroll.internal.application.formula.FormulaIdeService.TrialRequest;
import vn.yourhrm.payroll.internal.application.formula.FormulaIdeService.TrialView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The formula IDE (BR-PAY-006): try a formula text or version on one employee and pay period (intermediate values,
 * effect on the pay lines; nothing stored) and compare two versions (line diff).
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/formulas/{id}")
class FormulaIdeController {

    private final FormulaIdeService ide;

    FormulaIdeController(FormulaIdeService ide) {
        this.ide = ide;
    }

    record CompareRequest(UUID fromVersionId, UUID toVersionId, String toText) {
    }

    @PostMapping("/trial")
    @RequiresPermission(PayrollPermissions.FORMULA_TRIAL)
    public TrialView trial(@PathVariable UUID id, @RequestBody TrialRequest req) {
        return ide.trial(id, req);
    }

    /** Version against version. */
    @GetMapping("/compare")
    @RequiresPermission(PayrollPermissions.FORMULA_VIEW)
    public CompareView compare(@PathVariable UUID id, @RequestParam UUID from, @RequestParam UUID to) {
        return ide.compare(id, from, to, null);
    }

    /** Version against a text (the draft in the editor), or against another version. */
    @PostMapping("/compare")
    @RequiresPermission(PayrollPermissions.FORMULA_VIEW)
    public CompareView compareText(@PathVariable UUID id, @RequestBody CompareRequest req) {
        return ide.compare(id, req.fromVersionId(), req.toVersionId(), req.toText());
    }
}
