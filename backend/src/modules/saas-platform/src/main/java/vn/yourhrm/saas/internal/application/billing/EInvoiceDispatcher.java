package vn.yourhrm.saas.internal.application.billing;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider.Issued;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider.ProviderException;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider.Request;
import vn.yourhrm.saas.internal.application.billing.InvoiceService.InvoiceView;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Calls the e-invoice provider for approved drafts outside the approval transaction (PM D-dev1-10): once right after
 * the approval, then by {@link #drain} (scheduled, and on demand) with exponential back-off; after the last attempt
 * the e-invoice is FAILED ("dead") and the operator approves the draft again. Credentials of a real provider come from
 * the integration hub when it exists (not in this module).
 */
@Service
public class EInvoiceDispatcher {

    private static final Logger log = LoggerFactory.getLogger(EInvoiceDispatcher.class);

    public record DispatchReport(int pending, int issued, int failed) {
    }

    private final InvoiceService invoices;
    private final InvoiceStore store;
    private final EInvoiceProvider provider;
    private final BusinessClock clock;
    private final int maxAttempts;

    public EInvoiceDispatcher(InvoiceService invoices, InvoiceStore store, EInvoiceProvider provider,
            BusinessClock clock, @Value("${yhrm.saas.billing.einvoice.max-attempts:5}") int maxAttempts) {
        this.invoices = invoices;
        this.store = store;
        this.provider = provider;
        this.clock = clock;
        this.maxAttempts = maxAttempts;
    }

    /** Approves the draft, calls the provider once and returns the invoice as it is then. */
    public InvoiceView issueNow(UUID tenantId, UUID invoiceId) {
        invoices.approve(tenantId, invoiceId);
        dispatch(tenantId, invoiceId);
        return invoices.get(tenantId, invoiceId);
    }

    /** One provider call for a pending draft; true when issued. */
    public boolean dispatch(UUID tenantId, UUID invoiceId) {
        Request request = invoices.pendingRequest(tenantId, invoiceId);
        if (request == null) {
            return false;
        }
        Issued issued;
        try {
            issued = provider.issue(request);
        } catch (ProviderException | IllegalStateException e) {
            log.warn("E-invoice provider refused invoice {}: {}", request.internalNo(), e.getMessage());
            invoices.issueFailed(tenantId, invoiceId, e.getMessage(), maxAttempts);
            return false;
        }
        invoices.completeIssue(tenantId, invoiceId, issued);
        return true;
    }

    public DispatchReport drain() {
        List<UUID[]> due = invoices.pendingDue(clock.now());
        int ok = 0;
        for (UUID[] d : due) {
            try {
                if (dispatch(d[0], d[1])) {
                    ok++;
                }
            } catch (RuntimeException e) {
                log.warn("E-invoice dispatch of {} failed", d[1], e);
            }
        }
        return new DispatchReport(due.size(), ok, due.size() - ok);
    }
}
