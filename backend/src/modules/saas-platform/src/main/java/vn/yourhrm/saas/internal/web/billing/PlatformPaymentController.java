package vn.yourhrm.saas.internal.web.billing;

import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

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
import vn.yourhrm.saas.internal.application.billing.CreditService;
import vn.yourhrm.saas.internal.application.billing.CreditService.CreditView;
import vn.yourhrm.saas.internal.application.billing.PaymentService;
import vn.yourhrm.saas.internal.application.billing.PaymentService.ImportReport;
import vn.yourhrm.saas.internal.application.billing.PaymentService.ManualInput;
import vn.yourhrm.saas.internal.application.billing.PaymentService.MatchInput;
import vn.yourhrm.saas.internal.application.billing.PaymentService.StatementInput;
import vn.yourhrm.saas.internal.infra.billing.PaymentStore.PaymentRow;
import vn.yourhrm.saas.internal.infra.billing.PaymentStore.StatementLine;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Payments and bank reconciliation of the back-office (BR-SAAS-016), role COMMERCIAL_ADMIN. */
@RestController
@RequestMapping("/api/v1/platform/billing")
class PlatformPaymentController {

    record Note(String note) {
    }

    private final PaymentService payments;
    private final CreditService credits;

    record Refund(java.math.BigDecimal amount, String reason) {
    }

    @GetMapping("/tenants/{tenantId}/credits")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public CreditView credits(@PathVariable UUID tenantId) {
        return BillingOperatorCall.call(() -> credits.view(tenantId));
    }

    /** A manual refund of the credit balance on the customer's request (D-dev1-14). */
    @PostMapping("/tenants/{tenantId}/credits/refunds")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public CreditView refund(@PathVariable UUID tenantId, @RequestBody Refund body) {
        return BillingOperatorCall.call(() -> credits.refund(tenantId, body == null ? null : body.amount(),
                body == null ? null : body.reason()));
    }

    PlatformPaymentController(PaymentService payments, CreditService credits) {
        this.credits = credits;
        this.payments = payments;
    }

    @GetMapping("/payments")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public List<PaymentRow> list(@RequestParam(required = false) UUID tenantId,
            @RequestParam(required = false) String status, @RequestParam(required = false) Integer limit) {
        return BillingOperatorCall.call(() -> payments.list(tenantId, status, limit));
    }

    @PostMapping("/tenants/{tenantId}/invoices/{invoiceId}/payments")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public PaymentRow manual(@PathVariable UUID tenantId, @PathVariable UUID invoiceId, @RequestBody ManualInput body) {
        return BillingOperatorCall.call(() -> payments.recordManual(tenantId, invoiceId, body));
    }

    @PostMapping("/reconciliation/statements")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public ImportReport importStatement(@RequestBody StatementInput body) {
        return BillingOperatorCall.call(() -> payments.importStatement(body));
    }

    @GetMapping("/reconciliation/lines")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public List<StatementLine> lines(@RequestParam(required = false) String status,
            @RequestParam(required = false) Integer limit) {
        return BillingOperatorCall.call(() -> payments.lines(status, limit));
    }

    @PostMapping("/reconciliation/lines/{lineId}/match")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public StatementLine match(@PathVariable UUID lineId, @RequestBody MatchInput body) {
        return BillingOperatorCall.call(() -> payments.matchLine(lineId, body));
    }

    @PostMapping("/reconciliation/lines/{lineId}/ignore")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public StatementLine ignore(@PathVariable UUID lineId, @RequestBody Note body) {
        return BillingOperatorCall.call(() -> payments.ignoreLine(lineId, body == null ? null : body.note()));
    }
}
