package vn.yourhrm.saas.internal.web.billing;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.billing.CatalogueService;
import vn.yourhrm.saas.internal.application.billing.InvoiceService;
import vn.yourhrm.saas.internal.application.billing.PlanChangeService;
import vn.yourhrm.saas.internal.application.billing.PlanChangeService.ChangeInput;
import vn.yourhrm.saas.internal.application.billing.PlanChangeService.Preview;
import vn.yourhrm.saas.internal.application.billing.PlanChangeService.SubscriptionView;
import vn.yourhrm.saas.internal.application.billing.SelfService;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.Redemption;
import vn.yourhrm.saas.internal.application.billing.InvoiceService.InvoiceView;
import vn.yourhrm.saas.internal.application.billing.UsageMeteringService;
import vn.yourhrm.saas.internal.application.billing.UsageMeteringService.UsageSummary;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore.InvoiceRow;
import vn.yourhrm.shared.auth.api.AllowedWhileSuspended;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The Tenant Owner's billing pages: subscription and plan change with proration (BR-SAAS-011), promotion codes
 * (010), metered usage (013), invoices (014/015).
 */
@RestController
@RequestMapping("/api/v1/saas/billing")
class TenantBillingController {

    private final UsageMeteringService metering;
    private final InvoiceService invoices;
    private final PlanChangeService plans;
    private final CatalogueService catalogue;

    record PromoBody(String code) {
    }

    TenantBillingController(UsageMeteringService metering, InvoiceService invoices, PlanChangeService plans,
            CatalogueService catalogue) {
        this.metering = metering;
        this.invoices = invoices;
        this.plans = plans;
        this.catalogue = catalogue;
    }

    private static java.util.UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static String actor() {
        return "tenant-user:" + TenantContext.current().userAccountId();
    }

    @GetMapping("/subscription")
    @RequiresPermission(value = SaasPermissions.BILLING_VIEW, tenantWide = true)
    @AllowedWhileSuspended(reason = "The owner of a suspended tenant sees what is subscribed in order to settle it")
    public SubscriptionView subscription() {
        UUID t = tenant();
        return SelfService.call("subscription", () -> plans.subscription(t));
    }

    @PostMapping("/plan-change/preview")
    @RequiresPermission(value = SaasPermissions.BILLING_UPDATE, tenantWide = true)
    public Preview preview(@RequestBody ChangeInput body) {
        UUID t = tenant();
        ChangeInput in = body == null ? null : new ChangeInput(body.planVersionId(), body.billingCycle(),
                body.committedSeats(), null);
        return SelfService.call("plan-change", () -> plans.preview(t, in, false));
    }

    @PostMapping("/plan-change")
    @RequiresPermission(value = SaasPermissions.BILLING_UPDATE, tenantWide = true)
    public Preview change(@RequestBody ChangeInput body) {
        UUID t = tenant();
        String actor = actor();
        ChangeInput in = body == null ? null : new ChangeInput(body.planVersionId(), body.billingCycle(),
                body.committedSeats(), null);
        return SelfService.call("plan-change", () -> plans.apply(t, in, false, actor));
    }

    @PostMapping("/promotions")
    @RequiresPermission(value = SaasPermissions.BILLING_UPDATE, tenantWide = true)
    public Redemption redeem(@RequestBody PromoBody body) {
        UUID t = tenant();
        UUID user = TenantContext.current().userAccountId();
        return SelfService.call("promotion", () -> catalogue.redeemSelfService(t, body == null ? null : body.code(),
                user));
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
