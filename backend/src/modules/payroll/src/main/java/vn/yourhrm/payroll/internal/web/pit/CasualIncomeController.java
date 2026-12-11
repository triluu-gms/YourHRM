package vn.yourhrm.payroll.internal.web.pit;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.CasualIncomeService;
import vn.yourhrm.payroll.internal.application.pit.CasualIncomeService.PayeeRequest;
import vn.yourhrm.payroll.internal.application.pit.CasualIncomeService.PayeeView;
import vn.yourhrm.payroll.internal.application.pit.CasualIncomeService.PaymentRequest;
import vn.yourhrm.payroll.internal.application.pit.CasualIncomeService.PaymentView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Casual payees and their payments with 10% / 20% withholding (US-PAY-075). */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/casual")
class CasualIncomeController {

    private final CasualIncomeService casual;

    CasualIncomeController(CasualIncomeService casual) {
        this.casual = casual;
    }

    record VersionRequest(Integer version) {
    }

    @PostMapping("/payees")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public PayeeView createPayee(@RequestBody PayeeRequest r) {
        return casual.createPayee(r);
    }

    @PutMapping("/payees/{id}")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public PayeeView updatePayee(@PathVariable UUID id, @RequestBody PayeeRequest r) {
        return casual.updatePayee(id, r);
    }

    @GetMapping("/payees/{id}")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public PayeeView payee(@PathVariable UUID id) {
        return casual.payee(id);
    }

    @GetMapping("/payees")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public List<PayeeView> payees(@RequestParam(required = false) String name,
            @RequestParam(required = false) String idNumber, @RequestParam(required = false) String status) {
        return casual.payees(name, idNumber, status);
    }

    @PostMapping("/payments")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public PaymentView createPayment(@RequestBody PaymentRequest r) {
        return casual.createPayment(r);
    }

    @PutMapping("/payments/{id}")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public PaymentView updatePayment(@PathVariable UUID id, @RequestBody PaymentRequest r) {
        return casual.updatePayment(id, r);
    }

    @PostMapping("/payments/{id}/approve")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public PaymentView approve(@PathVariable UUID id, @RequestBody(required = false) VersionRequest r) {
        return casual.approve(id, r == null ? null : r.version());
    }

    @PostMapping("/payments/{id}/paid")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public PaymentView paid(@PathVariable UUID id, @RequestBody(required = false) VersionRequest r) {
        return casual.markPaid(id, r == null ? null : r.version());
    }

    @PostMapping("/payments/{id}/cancel")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public PaymentView cancel(@PathVariable UUID id, @RequestBody(required = false) VersionRequest r) {
        return casual.cancel(id, r == null ? null : r.version());
    }

    @GetMapping("/payments")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public List<PaymentView> payments(@RequestParam(required = false) UUID casualPayeeId,
            @RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromMonth,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toMonth) {
        return casual.payments(casualPayeeId, legalEntityId, fromMonth, toMonth);
    }
}
