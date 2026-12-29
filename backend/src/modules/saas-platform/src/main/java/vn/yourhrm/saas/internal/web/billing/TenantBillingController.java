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
import vn.yourhrm.saas.internal.application.billing.DunningService;
import vn.yourhrm.saas.internal.application.billing.SelfService;
import vn.yourhrm.saas.internal.application.billing.TrialService;
import vn.yourhrm.saas.internal.infra.billing.TrialStore.TrialTenant;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.Redemption;
import vn.yourhrm.saas.internal.application.billing.InvoiceService.InvoiceView;
import vn.yourhrm.saas.internal.application.billing.PaymentService;
import vn.yourhrm.saas.internal.infra.billing.PaymentStore.PaymentRow;
import vn.yourhrm.saas.internal.application.billing.UsageMeteringService;
import vn.yourhrm.saas.internal.application.billing.UsageMeteringService.UsageSummary;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore.InvoiceRow;
import vn.yourhrm.shared.auth.api.AllowedWhileSuspended;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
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
    private final PaymentService payments;
    private final TrialService trials;
    private final vn.yourhrm.saas.internal.application.billing.TrialSampleDataService samples;
    private final vn.yourhrm.saas.internal.application.billing.CreditService credits;

    /** The credit balance and its ledger (receivables screen, D-dev1-14). */
    @GetMapping("/credits")
    @RequiresPermission(value = SaasPermissions.BILLING_VIEW, tenantWide = true)
    @AllowedWhileSuspended(reason = "The owner of a suspended tenant sees what was credited to settle the invoices")
    public vn.yourhrm.saas.internal.application.billing.CreditService.CreditView credits() {
        return credits.own();
    }

    record PromoBody(String code) {
    }

    record PayBody(String returnUrl) {
    }

    TenantBillingController(UsageMeteringService metering, InvoiceService invoices, PlanChangeService plans,
            CatalogueService catalogue, PaymentService payments, TrialService trials,
            vn.yourhrm.saas.internal.application.billing.CreditService credits,
            vn.yourhrm.saas.internal.application.billing.TrialSampleDataService samples) {
        this.samples = samples;
        this.credits = credits;
        this.trials = trials;
        this.metering = metering;
        this.invoices = invoices;
        this.plans = plans;
        this.catalogue = catalogue;
        this.payments = payments;
    }

    /** BR-SAAS-016: pays the invoice's balance online; the answer carries the gateway's checkout URL. */
    @BlockedDuringImpersonation("OWNER_ONLY")
    @PostMapping("/invoices/{invoiceId}/payments")
    @RequiresPermission(value = SaasPermissions.BILLING_UPDATE, tenantWide = true)
    @AllowedWhileSuspended(reason = "A tenant suspended for non-payment must be able to pay to be reactivated")
    public PaymentRow pay(@PathVariable UUID invoiceId, @RequestBody(required = false) PayBody body) {
        UUID t = tenant();
        UUID user = TenantContext.current().userAccountId();
        String back = body == null ? null : body.returnUrl();
        return SelfService.call("payment", () -> payments.startOnline(t, invoiceId, user, back));
    }

    @GetMapping("/payments")
    @RequiresPermission(value = SaasPermissions.BILLING_VIEW, tenantWide = true)
    @AllowedWhileSuspended(reason = "The owner of a suspended tenant sees the payments made")
    public List<PaymentRow> payments() {
        return payments.own();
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
    @AllowedWhileSuspended(reason = "An expired (read-only) trial previews the paid plans")
    public Preview preview(@RequestBody ChangeInput body) {
        UUID t = tenant();
        ChangeInput in = body == null ? null : new ChangeInput(body.planVersionId(), body.billingCycle(),
                body.committedSeats(), null);
        return SelfService.call("plan-change", () -> plans.preview(t, in, false));
    }

    /** The trial dates (BR-SAAS-005) for the owner's banner; 204-like null when not a trial tenant. */
    @GetMapping("/trial")
    @RequiresPermission(value = SaasPermissions.BILLING_VIEW, tenantWide = true)
    @AllowedWhileSuspended(reason = "An expired trial is read-only; its owner sees when it will be deleted")
    public TrialTenant trial() {
        return trials.own().orElse(null);
    }

    /** The Tenant Owner removes the sample data of the trial (D-dev1-16). */
    @BlockedDuringImpersonation("OWNER_ONLY")
    @org.springframework.web.bind.annotation.DeleteMapping("/trial/sample-data")
    @RequiresPermission(value = SaasPermissions.BILLING_UPDATE, tenantWide = true)
    public TrialTenant removeSampleData() {
        UUID t = TenantContext.current().tenantId();
        return SelfService.call("sample-data", () -> samples.remove(t));
    }

    @BlockedDuringImpersonation("OWNER_ONLY")
    @PostMapping("/plan-change")
    @RequiresPermission(value = SaasPermissions.BILLING_UPDATE, tenantWide = true)
    @AllowedWhileSuspended(reason = "An expired (read-only) trial converts to a paid plan to be reactivated")
    public Preview change(@RequestBody ChangeInput body) {
        UUID t = tenant();
        String actor = actor();
        ChangeInput in = body == null ? null : new ChangeInput(body.planVersionId(), body.billingCycle(),
                body.committedSeats(), null);
        return SelfService.call("plan-change", () -> plans.apply(t, in, false, actor));
    }

    @BlockedDuringImpersonation("OWNER_ONLY")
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

    /** The overdue banner of the admins (D-dev1-13): from D+15 on the oldest unpaid invoice, else null. */
    record OverdueBanner(String invoiceNo, java.time.LocalDate dueDate, long daysOverdue, java.math.BigDecimal balance,
            String level) {
    }

    @GetMapping("/overdue")
    @RequiresPermission(value = SaasPermissions.BILLING_VIEW, tenantWide = true)
    @AllowedWhileSuspended(reason = "A tenant suspended for non-payment shows why and what to pay")
    public OverdueBanner overdue() {
        java.time.LocalDate today = java.time.LocalDate.now(vn.yourhrm.shared.common.time.BusinessClock.VIETNAM);
        return invoices.own().stream()
                .filter(i -> i.dueDate() != null && i.dueDate().isBefore(today) && i.balance().signum() > 0
                        && java.util.Set.of("ISSUED", "SENT").contains(i.status()))
                .min(java.util.Comparator.comparing(InvoiceRow::dueDate))
                .map(i -> {
                    long days = java.time.temporal.ChronoUnit.DAYS.between(i.dueDate(), today);
                    return new OverdueBanner(i.invoiceNo(), i.dueDate(), days, i.balance(),
                            days >= 60 ? "LOCKED" : days >= 30 ? "READ_ONLY" : "WARNING");
                })
                .filter(b -> b.daysOverdue() >= DunningService.WARNING_DAYS).orElse(null);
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
