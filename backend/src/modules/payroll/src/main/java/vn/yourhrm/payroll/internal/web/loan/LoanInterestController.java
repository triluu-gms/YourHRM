package vn.yourhrm.payroll.internal.web.loan;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.loan.LoanInterestService;
import vn.yourhrm.payroll.internal.application.loan.LoanInterestService.InterestView;
import vn.yourhrm.payroll.internal.application.loan.LoanInterestService.TermRequest;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Interest terms and interest schedule of a loan (BR-PAY-091 P2, Dev4 pay-p2). */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/loans/{id}/interest")
class LoanInterestController {

    private final LoanInterestService service;

    LoanInterestController(LoanInterestService service) {
        this.service = service;
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.LOAN_VIEW)
    public InterestView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PutMapping
    @RequiresPermission(PayrollPermissions.LOAN_UPDATE)
    public InterestView set(@PathVariable UUID id, @RequestBody TermRequest request) {
        return service.setTerms(id, request);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(PayrollPermissions.LOAN_UPDATE)
    public void remove(@PathVariable UUID id) {
        service.removeTerms(id);
    }
}
