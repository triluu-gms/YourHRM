package vn.yourhrm.saas.internal.application.billing;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.billing.CreditStore;
import vn.yourhrm.saas.internal.infra.billing.CreditStore.CreditEntry;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore.InvoiceRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The tenant's credit balance (số dư có, D-dev1-09/14). What an invoice was paid beyond what it now owes (an
 * overpayment, a downward adjustment, a replacement for less) leaves the invoice as a CREDIT entry: the invoice is
 * never changed into a negative amount and no negative line goes on an e-invoice. The balance is allocated at once to
 * the oldest unpaid invoice, then to the next ones when they are issued (APPLIED entries, counted in the invoice's
 * paid amount). A refund is manual, on the customer's request, with a reason, audited.
 */
@Service
public class CreditService {

    private final CreditStore store;
    private final InvoiceStore invoices;
    private final ObjectProvider<InvoiceService> invoiceService;
    private final ObjectProvider<DunningService> dunning;
    private final PlatformAudit audit;
    private final BusinessClock clock;

    public record CreditView(BigDecimal balance, List<CreditEntry> entries) {
    }

    public CreditService(CreditStore store, InvoiceStore invoices, ObjectProvider<InvoiceService> invoiceService,
            ObjectProvider<DunningService> dunning, PlatformAudit audit, BusinessClock clock) {
        this.store = store;
        this.invoices = invoices;
        this.invoiceService = invoiceService;
        this.dunning = dunning;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * Inside the caller's platform transaction: moves what {@code invoiceId} was paid beyond its amount to the credit
     * balance, then allocates the balance. Returns the credit created (0 when none).
     */
    public BigDecimal takeExcess(UUID tenantId, UUID invoiceId, String source, UUID paymentId) {
        InvoiceRow i = invoices.invoice(tenantId, invoiceId).orElseThrow();
        BigDecimal excess = i.balance().negate();
        if (excess.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        excess = excess.min(i.paidAmount());   // only money actually received becomes a credit
        if (excess.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        store.lockBalance(tenantId);
        invoices.addPaid(tenantId, invoiceId, excess.negate());
        store.insert(tenantId, i.billingPartyId(), "CREDIT", source, excess, invoiceId, paymentId, null,
                PlatformContext.operatorId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("invoiceNo", i.invoiceNo());
        detail.put("source", source);
        detail.put("amount", excess.toPlainString());
        audit.record("CREDIT_RECORDED", tenantId, detail);
        allocate(tenantId);
        return excess;
    }

    /** Inside the caller's platform transaction: applies the balance to unpaid invoices, oldest due first. */
    public void allocate(UUID tenantId) {
        BigDecimal balance = store.lockBalance(tenantId);
        if (balance.signum() <= 0) {
            return;
        }
        for (InvoiceRow i : invoices.unpaid(tenantId)) {
            if (balance.signum() <= 0) {
                break;
            }
            BigDecimal x = balance.min(i.balance());
            if (x.signum() <= 0) {
                continue;
            }
            invoices.addPaid(tenantId, i.id(), x);
            store.insert(tenantId, i.billingPartyId(), "APPLIED", null, x, i.id(), null, null,
                    PlatformContext.operatorId());
            invoiceService.getObject().settle(tenantId, i.id());
            audit.record("CREDIT_APPLIED", tenantId, Map.of("invoiceNo", i.invoiceNo(), "amount", x.toPlainString()));
            balance = balance.subtract(x);
            dunning.getObject().reactivate(tenantId, i.id(), clock.today());
        }
    }

    /** A manual refund of (part of) the balance, on the customer's request. */
    @PlatformTransactional
    public CreditView refund(UUID tenantId, BigDecimal amount, String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A refund needs the customer's request as reason");
        }
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 0) {
            throw ApiException.unprocessable("invalid-amount", "The refund is a positive whole number of VND");
        }
        BigDecimal balance = store.lockBalance(tenantId);
        if (amount.compareTo(balance) > 0) {
            throw ApiException.unprocessable("refund-exceeds-balance", "The credit balance is " + balance.toPlainString()
                    + " VND");
        }
        store.insert(tenantId, null, "REFUND", null, amount, null, null, reason.strip(),
                PlatformContext.operatorId());
        audit.record("CREDIT_REFUNDED", tenantId, Map.of("amount", amount.toPlainString(), "reason", reason.strip()));
        return new CreditView(store.balance(tenantId), store.entries(tenantId));
    }

    @PlatformTransactional(readOnly = true)
    public CreditView view(UUID tenantId) {
        return new CreditView(store.balance(tenantId), store.entries(tenantId));
    }

    /** The bound tenant's balance and ledger (receivables screen of the owner). */
    @SaasTransactional(readOnly = true)
    public CreditView own() {
        return new CreditView(store.ownBalance(), store.own());
    }
}
