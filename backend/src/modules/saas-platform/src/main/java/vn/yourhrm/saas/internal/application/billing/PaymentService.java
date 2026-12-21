package vn.yourhrm.saas.internal.application.billing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.billing.PaymentGateway.CallbackResult;
import vn.yourhrm.saas.internal.application.billing.PaymentGateway.Checkout;
import vn.yourhrm.saas.internal.application.billing.PaymentGateway.CheckoutRequest;
import vn.yourhrm.saas.internal.application.billing.PaymentGateway.InvalidCallbackException;
import vn.yourhrm.saas.internal.domain.billing.Pricing;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore.InvoiceRow;
import vn.yourhrm.saas.internal.infra.billing.PaymentStore;
import vn.yourhrm.saas.internal.infra.billing.PaymentStore.PaymentRow;
import vn.yourhrm.saas.internal.infra.billing.PaymentStore.StatementLine;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Payments and reconciliation (BR-SAAS-016):
 * <ul>
 *   <li><b>Online</b>: the Tenant Owner starts a payment of an issued invoice's balance; the {@link PaymentGateway}
 *       returns the checkout URL; the gateway's signed callback ({@code /api/v1/public/payments/{provider}/callback})
 *       settles it, idempotently (a repeated callback changes nothing; an amount that differs from the attempt is
 *       refused).</li>
 *   <li><b>Bank transfer</b>: the operator imports statement lines; a line whose content carries an invoice's payment
 *       reference ({@code YH} + digits) is matched and recorded as a payment, the rest stays UNMATCHED for a manual
 *       match or IGNORED with a note. A bank reference is imported once.</li>
 *   <li><b>Manual</b>: the operator records a payment received otherwise.</li>
 * </ul>
 * A succeeded payment adds to the invoice's paid amount, marks it PAID when nothing is owed (an overpayment leaves a
 * credit balance), sends a receipt e-mail and lifts a dunning suspension at once ({@link DunningService#reactivate}).
 */
@Service
public class PaymentService {

    private static final Pattern REF = Pattern.compile("YH\\d{12,}");
    private static final Set<String> PAYABLE = Set.of("ISSUED", "SENT", "PAID");

    public record StatementLineInput(String bankTxnRef, LocalDate valueDate, BigDecimal amount, String content) {
    }

    public record StatementInput(String statementRef, List<StatementLineInput> lines) {
    }

    public record ImportReport(String statementRef, int imported, int duplicates, int matched, int unmatched) {
    }

    public record ManualInput(BigDecimal amount, String reference) {
    }

    public record MatchInput(UUID tenantId, UUID invoiceId, String note) {
    }

    private final PaymentStore store;
    private final InvoiceStore invoices;
    private final InvoiceService invoiceService;
    private final DunningService dunning;
    private final ObjectProvider<PaymentGateway> gateways;
    private final PlatformAudit audit;
    private final BillingNotices notices;
    private final BusinessClock clock;
    private final CreditService credits;

    public PaymentService(PaymentStore store, InvoiceStore invoices, InvoiceService invoiceService,
            DunningService dunning, ObjectProvider<PaymentGateway> gateways, PlatformAudit audit,
            BillingNotices notices, BusinessClock clock, CreditService credits) {
        this.credits = credits;
        this.store = store;
        this.invoices = invoices;
        this.invoiceService = invoiceService;
        this.dunning = dunning;
        this.gateways = gateways;
        this.audit = audit;
        this.notices = notices;
        this.clock = clock;
    }

    // ------------------------------------------------------------------------------------------------ online

    /** Starts an online payment of the invoice's balance (Tenant Owner self-service). */
    @PlatformTransactional
    public PaymentRow startOnline(UUID tenantId, UUID invoiceId, UUID tenantUserId, String returnUrl) {
        InvoiceRow i = payable(tenantId, invoiceId);
        PaymentGateway g = gateways.orderedStream().findFirst().orElseThrow(() -> new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "payment-gateway-unavailable", "No payment gateway is configured",
                Map.of()));
        UUID id = Ids.newId();
        store.insert(tenantId, id, invoiceId, "GATEWAY", g.code(), i.balance(), "PENDING", null, null, tenantUserId);
        Checkout c = g.start(new CheckoutRequest(id, i.invoiceNo(), i.paymentRef(), i.balance(), returnUrl));
        store.setCheckout(tenantId, id, c.providerTxnId(), c.checkoutUrl());
        audit.record("PAYMENT_STARTED", tenantId, Map.of("invoiceNo", i.invoiceNo(), "provider", g.code(),
                "requestedBy", "tenant-user:" + tenantUserId));
        return store.payment(tenantId, id).orElseThrow();
    }

    /** The gateway's server-to-server callback (anonymous, signed). Idempotent. */
    @PlatformTransactional
    public PaymentRow callback(String provider, String body, Map<String, String> headers) {
        PaymentGateway g = gateways.orderedStream().filter(x -> x.code().equalsIgnoreCase(provider)).findFirst()
                .orElseThrow(() -> ApiException.notFound("payment-provider", provider));
        CallbackResult r;
        try {
            r = g.verify(body, headers);
        } catch (InvalidCallbackException e) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid-callback", e.getMessage(), Map.of());
        }
        PaymentRow p = store.lockByTxn(g.code(), r.providerTxnId())
                .orElseThrow(() -> ApiException.notFound("payment", r.providerTxnId()));
        if (!"PENDING".equals(p.status())) {
            return p;    // already settled: a repeated callback
        }
        if ("SUCCEEDED".equals(r.status())) {
            if (r.amount() == null || r.amount().compareTo(p.amount()) != 0) {
                store.setStatus(p.tenantId(), p.id(), "FAILED", "Amount " + r.amount() + " differs from " + p.amount());
                audit.record("PAYMENT_AMOUNT_MISMATCH", p.tenantId(), Map.of("txn", r.providerTxnId()));
                return store.payment(p.tenantId(), p.id()).orElseThrow();
            }
            store.setStatus(p.tenantId(), p.id(), "SUCCEEDED", null);
            applied(p.tenantId(), p.invoiceId(), p.amount(), g.code());
        } else {
            store.setStatus(p.tenantId(), p.id(), "FAILED", r.failure());
        }
        return store.payment(p.tenantId(), p.id()).orElseThrow();
    }

    // ------------------------------------------------------------------------------------------------ manual

    @PlatformTransactional
    public PaymentRow recordManual(UUID tenantId, UUID invoiceId, ManualInput in) {
        if (in == null || in.amount() == null || in.amount().signum() <= 0 || in.reference() == null
                || in.reference().isBlank()) {
            throw ApiException.unprocessable("invalid-payment", "A positive amount and a reference are required");
        }
        payable(tenantId, invoiceId);
        UUID id = Ids.newId();
        store.insert(tenantId, id, invoiceId, "MANUAL", null, Pricing.vnd(in.amount()), "SUCCEEDED",
                in.reference().strip(), null, PlatformContext.operatorId());
        applied(tenantId, invoiceId, Pricing.vnd(in.amount()), "MANUAL");
        return store.payment(tenantId, id).orElseThrow();
    }

    // ------------------------------------------------------------------------------------------------ bank statements

    @PlatformTransactional
    public ImportReport importStatement(StatementInput in) {
        if (in == null || in.statementRef() == null || in.statementRef().isBlank() || in.lines() == null
                || in.lines().isEmpty()) {
            throw ApiException.unprocessable("invalid-statement", "statementRef and at least one line are required");
        }
        int imported = 0;
        int duplicates = 0;
        int matched = 0;
        for (StatementLineInput l : in.lines()) {
            if (l == null || l.bankTxnRef() == null || l.bankTxnRef().isBlank() || l.valueDate() == null
                    || l.amount() == null || l.amount().signum() <= 0 || l.content() == null) {
                throw ApiException.unprocessable("invalid-statement",
                        "Each line needs bankTxnRef, valueDate, a positive amount and the transfer content");
            }
            UUID lineId = Ids.newId();
            if (!store.insertLine(lineId, in.statementRef().strip(), l.bankTxnRef().strip(), l.valueDate(),
                    Pricing.vnd(l.amount()), l.content(), PlatformContext.operatorId())) {
                duplicates++;
                continue;
            }
            imported++;
            Optional<InvoiceRow> inv = reference(l.content()).flatMap(invoices::byPaymentRef)
                    .filter(i -> PAYABLE.contains(i.status()));
            if (inv.isPresent()) {
                match(store.lockLine(lineId).orElseThrow(), inv.get(), "auto: payment reference");
                matched++;
            }
        }
        audit.record("BANK_STATEMENT_IMPORTED", null, Map.of("statementRef", in.statementRef(),
                "imported", imported, "matched", matched));
        return new ImportReport(in.statementRef(), imported, duplicates, matched, imported - matched);
    }

    @PlatformTransactional
    public StatementLine matchLine(UUID lineId, MatchInput in) {
        StatementLine l = store.lockLine(lineId).orElseThrow(() -> ApiException.notFound("statement-line", lineId));
        if (!"UNMATCHED".equals(l.status())) {
            throw ApiException.conflict("statement-line-done", "The line is " + l.status());
        }
        if (in == null || in.tenantId() == null || in.invoiceId() == null) {
            throw ApiException.unprocessable("invalid-match", "tenantId and invoiceId are required");
        }
        InvoiceRow i = payable(in.tenantId(), in.invoiceId());
        match(l, invoices.lock(i.tenantId(), i.id()).orElseThrow(),
                in.note() == null || in.note().isBlank() ? "manual match" : in.note().strip());
        return store.lockLine(lineId).orElseThrow();
    }

    @PlatformTransactional
    public StatementLine ignoreLine(UUID lineId, String note) {
        StatementLine l = store.lockLine(lineId).orElseThrow(() -> ApiException.notFound("statement-line", lineId));
        if (!"UNMATCHED".equals(l.status())) {
            throw ApiException.conflict("statement-line-done", "The line is " + l.status());
        }
        if (note == null || note.isBlank()) {
            throw ApiException.unprocessable("reason-required", "Say why the line is ignored (e.g. not a customer payment)");
        }
        store.ignoreLine(lineId, note.strip(), PlatformContext.operatorId());
        return store.lockLine(lineId).orElseThrow();
    }

    private void match(StatementLine l, InvoiceRow i, String note) {
        UUID paymentId = Ids.newId();
        store.insert(i.tenantId(), paymentId, i.id(), "BANK_TRANSFER", null, l.amount(), "SUCCEEDED",
                l.bankTxnRef(), l.id(), PlatformContext.operatorId());
        store.matchLine(l.id(), i.tenantId(), i.id(), paymentId, note, PlatformContext.operatorId());
        applied(i.tenantId(), i.id(), l.amount(), "BANK_TRANSFER");
    }

    static Optional<String> reference(String content) {
        Matcher m = REF.matcher(content.toUpperCase(Locale.ROOT).replaceAll("[\\s.\\-_]", ""));
        return m.find() ? Optional.of(m.group()) : Optional.empty();
    }

    // ------------------------------------------------------------------------------------------------ common

    private InvoiceRow payable(UUID tenantId, UUID invoiceId) {
        InvoiceRow i = invoices.lock(tenantId, invoiceId).orElseThrow(() -> ApiException.notFound("invoice", invoiceId));
        if (!PAYABLE.contains(i.status())) {
            throw ApiException.conflict("invoice-not-payable", "Invoice " + i.invoiceNo() + " is " + i.status());
        }
        if (i.balance().signum() <= 0) {
            throw ApiException.conflict("invoice-paid", "Invoice " + i.invoiceNo() + " is paid");
        }
        return i;
    }

    private void applied(UUID tenantId, UUID invoiceId, BigDecimal amount, String method) {
        invoices.addPaid(tenantId, invoiceId, amount);
        invoiceService.settle(tenantId, invoiceId);
        BigDecimal credit = credits.takeExcess(tenantId, invoiceId, "OVERPAYMENT", null);
        InvoiceRow i = invoices.invoice(tenantId, invoiceId).orElseThrow();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("invoiceNo", i.invoiceNo());
        detail.put("method", method);
        detail.put("amount", amount.toPlainString());
        detail.put("balance", i.balance().toPlainString());
        audit.record("PAYMENT_RECEIVED", tenantId, detail);
        boolean reactivated = dunning.reactivate(tenantId, invoiceId, clock.today());
        notices.send(tenantId, "PAYMENT_RECEIVED", invoiceId, i.buyerEmail(),
                "Đã nhận thanh toán hóa đơn " + i.invoiceNo() + " / Payment received",
                """
                        YourHRM đã nhận %s VND cho hóa đơn %s. Số còn phải trả: %s VND.%s%s

                        We received %s VND for invoice %s. Remaining balance: %s VND.
                        """.formatted(amount.toBigInteger(), i.invoiceNo(), i.balance().max(BigDecimal.ZERO)
                                .toBigInteger(), reactivated ? "\nTài khoản đã được mở lại." : "",
                        credit.signum() > 0 ? "\nSố tiền trả dư " + credit.toBigInteger()
                                + " VND được ghi vào số dư có của quý khách và tự trừ vào hóa đơn kế tiếp." : "",
                        amount.toBigInteger(), i.invoiceNo(), i.balance().max(BigDecimal.ZERO).toBigInteger()));
    }

    // ------------------------------------------------------------------------------------------------ reads

    @PlatformTransactional(readOnly = true)
    public List<PaymentRow> list(UUID tenantId, String status, Integer limit) {
        return store.list(tenantId, status, limit == null ? 200 : Math.min(Math.max(limit, 1), 1000));
    }

    @PlatformTransactional(readOnly = true)
    public List<StatementLine> lines(String status, Integer limit) {
        return store.lines(status, limit == null ? 200 : Math.min(Math.max(limit, 1), 1000));
    }

    @SaasTransactional(readOnly = true)
    public List<PaymentRow> own() {
        return new ArrayList<>(store.own(500));
    }
}
