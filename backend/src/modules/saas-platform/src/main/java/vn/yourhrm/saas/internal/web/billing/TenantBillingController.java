package vn.yourhrm.saas.internal.web.billing;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.billing.InvoiceService;
import vn.yourhrm.saas.internal.application.billing.InvoiceService.InvoiceView;
import vn.yourhrm.saas.internal.application.billing.UsageMeteringService;
import vn.yourhrm.saas.internal.application.billing.UsageMeteringService.UsageSummary;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore.InvoiceRow;
import vn.yourhrm.shared.auth.api.AllowedWhileSuspended;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** The Tenant Owner's billing pages: metered usage (BR-SAAS-013), invoices (BR-SAAS-014/015). */
@RestController
@RequestMapping("/api/v1/saas/billing")
class TenantBillingController {

    private final UsageMeteringService metering;
    private final InvoiceService invoices;

    TenantBillingController(UsageMeteringService metering, InvoiceService invoices) {
        this.metering = metering;
        this.invoices = invoices;
    }

    @GetMapping("/usage")
    @RequiresPermission(value = SaasPermissions.BILLING_VIEW, tenantWide = true)
    @AllowedWhileSuspended(reason = "The owner of a suspended tenant sees what is billed in order to settle it")
    public UsageSummary usage(@RequestParam YearMonth month) {
        return metering.own(month);
    }

    @GetMapping("/invoices")
    @RequiresPermission(value = SaasPermissions.BILLING_VIEW, tenantWide = true)
    @AllowedWhileSuspended(reason = "The owner of a suspended tenant sees the invoices to settle them")
    public List<InvoiceRow> invoices() {
        return invoices.own();
    }

    @GetMapping("/invoices/{invoiceId}")
    @RequiresPermission(value = SaasPermissions.BILLING_VIEW, tenantWide = true)
    @AllowedWhileSuspended(reason = "The owner of a suspended tenant sees the invoices to settle them")
    public InvoiceView invoice(@PathVariable UUID invoiceId) {
        return invoices.ownInvoice(invoiceId);
    }
}
