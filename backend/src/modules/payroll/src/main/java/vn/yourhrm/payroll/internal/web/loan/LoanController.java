package vn.yourhrm.payroll.internal.web.loan;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.LoanBalances.Summary;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.loan.LoanService;
import vn.yourhrm.payroll.internal.application.loan.LoanService.CreateRequest;
import vn.yourhrm.payroll.internal.application.loan.LoanService.LoanView;
import vn.yourhrm.payroll.internal.application.loan.LoanService.PauseRequest;
import vn.yourhrm.payroll.internal.application.loan.LoanService.RepaymentRequest;
import vn.yourhrm.payroll.internal.application.loan.LoanService.ResumeRequest;
import vn.yourhrm.payroll.internal.application.loan.LoanService.WriteOffRequest;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Employee loans and advances (US-PAY-089): C&amp;B creates, submits for approval, pauses, resumes, records early
 * repayments and writes off; the balance of an employment (IF-PAY-P-09) and the employee's own loans on ESS
 * (US-PAY-090, SELF scope).
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll")
class LoanController {

    private final LoanService loans;

    LoanController(LoanService loans) {
        this.loans = loans;
    }

    @GetMapping("/loans")
    @RequiresPermission(PayrollPermissions.LOAN_VIEW)
    public List<LoanView> list(@RequestParam(required = false) UUID employmentId,
            @RequestParam(required = false) UUID legalEntityId, @RequestParam(required = false) String status) {
        return loans.list(employmentId, legalEntityId, status);
    }

    @GetMapping("/loans/{id}")
    @RequiresPermission(PayrollPermissions.LOAN_VIEW)
    public LoanView get(@PathVariable UUID id) {
        return loans.get(id);
    }

    @GetMapping("/loans/balance")
    @RequiresPermission(PayrollPermissions.LOAN_VIEW)
    public Summary balance(@RequestParam UUID employmentId) {
        return loans.balanceOf(employmentId);
    }

    @PostMapping("/loans")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.LOAN_UPDATE)
    public LoanView create(@RequestBody CreateRequest r) {
        return loans.create(r);
    }

    @PostMapping("/loans/{id}/submit")
    @RequiresPermission(PayrollPermissions.LOAN_UPDATE)
    public LoanView submit(@PathVariable UUID id, @RequestParam(required = false) Integer version) {
        return loans.submit(id, version);
    }

    @PostMapping("/loans/{id}/cancel")
    @RequiresPermission(PayrollPermissions.LOAN_UPDATE)
    public LoanView cancel(@PathVariable UUID id, @RequestParam(required = false) Integer version) {
        return loans.cancel(id, version);
    }

    @PostMapping("/loans/{id}/pause")
    @RequiresPermission(PayrollPermissions.LOAN_UPDATE)
    public LoanView pause(@PathVariable UUID id, @RequestBody PauseRequest r) {
        return loans.pause(id, r);
    }

    @PostMapping("/loans/{id}/resume")
    @RequiresPermission(PayrollPermissions.LOAN_UPDATE)
    public LoanView resume(@PathVariable UUID id, @RequestBody ResumeRequest r) {
        return loans.resume(id, r);
    }

    @PostMapping("/loans/{id}/repayments")
    @RequiresPermission(PayrollPermissions.LOAN_UPDATE)
    public LoanView repay(@PathVariable UUID id, @RequestBody RepaymentRequest r) {
        return loans.repay(id, r);
    }

    @PostMapping("/loans/{id}/write-off")
    @RequiresPermission(PayrollPermissions.LOAN_UPDATE)
    public LoanView writeOff(@PathVariable UUID id, @RequestBody WriteOffRequest r) {
        return loans.writeOff(id, r);
    }

    /** ESS: the employee's own loans and advances with schedule and movements. */
    @GetMapping("/ess/loans")
    @RequiresPermission(PayrollPermissions.LOAN_SELF)
    public List<LoanView> mine(@RequestParam UUID employmentId) {
        return loans.mine(employmentId);
    }
}
