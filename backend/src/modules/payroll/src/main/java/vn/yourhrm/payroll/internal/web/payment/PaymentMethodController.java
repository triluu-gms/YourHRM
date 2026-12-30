package vn.yourhrm.payroll.internal.web.payment;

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
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.payment.PaymentMethodService;
import vn.yourhrm.payroll.internal.application.payment.PaymentMethodService.CashPaidRequest;
import vn.yourhrm.payroll.internal.application.payment.PaymentMethodService.EndRequest;
import vn.yourhrm.payroll.internal.application.payment.PaymentMethodService.MethodRequest;
import vn.yourhrm.payroll.internal.infra.payment.PaymentStore.CashRow;
import vn.yourhrm.payroll.internal.infra.payment.PaymentStore.Method;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Payment methods of employees (transfer / cash / mixed) and the cash pay lists of runs (BR-PAY-111). */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll")
class PaymentMethodController {

    private final PaymentMethodService service;

    PaymentMethodController(PaymentMethodService service) {
        this.service = service;
    }

    @GetMapping("/payment-methods")
    @RequiresPermission(PayrollPermissions.PAYMENT_METHOD_VIEW)
    public List<Method> list(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) UUID employmentId) {
        return service.list(legalEntityId, employmentId);
    }

    @PostMapping("/payment-methods")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.PAYMENT_METHOD_UPDATE)
    public Method create(@RequestBody MethodRequest request) {
        return service.create(request);
    }

    /** Ends ({@code validTo}) or cancels (no date) a payment method. */
    @PostMapping("/payment-methods/{id}/end")
    @RequiresPermission(PayrollPermissions.PAYMENT_METHOD_UPDATE)
    public Method end(@PathVariable UUID id, @RequestBody EndRequest request) {
        return service.end(id, request);
    }

    @GetMapping("/runs/{runId}/cash-payments")
    @RequiresPermission(PayrollPermissions.PAYMENT_METHOD_VIEW)
    public List<CashRow> cash(@PathVariable UUID runId) {
        return service.cash(runId);
    }

    @PostMapping("/cash-payments/{id}/paid")
    @RequiresPermission(PayrollPermissions.PAYMENT_METHOD_UPDATE)
    public CashRow paid(@PathVariable UUID id, @RequestBody CashPaidRequest request) {
        return service.markPaid(id, request);
    }
}
