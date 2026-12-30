package vn.yourhrm.payroll.internal.web.sidebt;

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
import vn.yourhrm.payroll.internal.application.sidebt.SiDebtService;
import vn.yourhrm.payroll.internal.application.sidebt.SiDebtService.DebtView;
import vn.yourhrm.payroll.internal.infra.sidebt.SiDebtStore.Payment;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** SI liabilities of a legal entity (BR-PAY-049): report, payments to VSS, employee arrears. Amounts in VND. */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/si-debts")
class SiDebtController {

    private final SiDebtService service;

    SiDebtController(SiDebtService service) {
        this.service = service;
    }

    @GetMapping("/report")
    @RequiresPermission(PayrollPermissions.SI_DEBT_VIEW)
    public SiDebtService.Report report(@RequestParam UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromMonth,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toMonth,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return service.report(legalEntityId, fromMonth, toMonth, asOf);
    }

    @GetMapping("/payments")
    @RequiresPermission(PayrollPermissions.SI_DEBT_VIEW)
    public List<Payment> payments(@RequestParam UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromMonth,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toMonth) {
        return service.payments(legalEntityId, fromMonth, toMonth);
    }

    @PostMapping("/payments")
    @RequiresPermission(PayrollPermissions.SI_DEBT_UPDATE)
    public Payment recordPayment(@RequestBody SiDebtService.PaymentRequest req) {
        return service.recordPayment(req);
    }

    @PostMapping("/payments/{id}/cancel")
    @RequiresPermission(PayrollPermissions.SI_DEBT_UPDATE)
    public Payment cancelPayment(@PathVariable UUID id, @RequestBody SiDebtService.CancelRequest req) {
        return service.cancelPayment(id, req);
    }

    @GetMapping("/employees")
    @RequiresPermission(PayrollPermissions.SI_DEBT_VIEW)
    public List<DebtView> debts(@RequestParam UUID legalEntityId, @RequestParam(required = false) UUID employmentId,
            @RequestParam(required = false) String status) {
        return service.debts(legalEntityId, employmentId, status);
    }

    @PostMapping("/employees")
    @RequiresPermission(PayrollPermissions.SI_DEBT_UPDATE)
    public DebtView recordDebt(@RequestBody SiDebtService.DebtRequest req) {
        return service.recordDebt(req);
    }

    @PostMapping("/employees/{id}/recover")
    @RequiresPermission(PayrollPermissions.SI_DEBT_UPDATE)
    public DebtView recover(@PathVariable UUID id, @RequestBody SiDebtService.RecoverRequest req) {
        return service.recover(id, req);
    }

    @PostMapping("/employees/{id}/waive")
    @RequiresPermission(PayrollPermissions.SI_DEBT_UPDATE)
    public DebtView waive(@PathVariable UUID id, @RequestBody SiDebtService.WaiveRequest req) {
        return service.waive(id, req);
    }
}
