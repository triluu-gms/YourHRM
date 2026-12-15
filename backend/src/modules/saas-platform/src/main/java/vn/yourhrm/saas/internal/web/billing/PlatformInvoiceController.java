package vn.yourhrm.saas.internal.web.billing;

import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.billing.BillingJobs;
import vn.yourhrm.saas.internal.application.billing.BillingProfileService;
import vn.yourhrm.saas.internal.application.billing.BillingProfileService.ProfileInput;
import vn.yourhrm.saas.internal.application.billing.BillingProfileService.ProfileView;
import vn.yourhrm.saas.internal.application.billing.InvoiceService;
import vn.yourhrm.saas.internal.application.billing.InvoiceService.CorrectionInput;
import vn.yourhrm.saas.internal.application.billing.InvoiceService.InvoiceView;
import vn.yourhrm.saas.internal.application.billing.InvoiceService.RunReport;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore.InvoiceRow;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Subscription invoices and e-invoices of the back-office (BR-SAAS-014/015), role COMMERCIAL_ADMIN. */
@RestController
@RequestMapping("/api/v1/platform/billing")
class PlatformInvoiceController {

    record Day(LocalDate day) {
    }

    private final InvoiceService invoices;
    private final BillingJobs jobs;
    private final BillingProfileService profiles;

    PlatformInvoiceController(InvoiceService invoices, BillingJobs jobs, BillingProfileService profiles) {
        this.invoices = invoices;
        this.jobs = jobs;
        this.profiles = profiles;
    }

    @GetMapping("/invoices")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public List<InvoiceRow> list(@RequestParam(required = false) UUID tenantId,
            @RequestParam(required = false) String status, @RequestParam(required = false) Integer limit) {
        return BillingOperatorCall.call(() -> invoices.list(tenantId, status, limit));
    }

    /** Drafts the invoice of the period containing {@code day} (default: last month). */
    @PostMapping("/tenants/{tenantId}/invoices")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public InvoiceView generate(@PathVariable UUID tenantId, @RequestBody(required = false) Day body) {
        LocalDate day = body == null || body.day() == null ? LocalDate.now().minusMonths(1) : body.day();
        return BillingOperatorCall.call(() -> invoices.generate(tenantId, day));
    }

    @GetMapping("/tenants/{tenantId}/invoices/{invoiceId}")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public InvoiceView get(@PathVariable UUID tenantId, @PathVariable UUID invoiceId) {
        return BillingOperatorCall.call(() -> invoices.get(tenantId, invoiceId));
    }

    @DeleteMapping("/tenants/{tenantId}/invoices/{invoiceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public void deleteDraft(@PathVariable UUID tenantId, @PathVariable UUID invoiceId) {
        BillingOperatorCall.call(() -> {
            invoices.deleteDraft(tenantId, invoiceId);
            return null;
        });
    }

    @PostMapping("/tenants/{tenantId}/invoices/{invoiceId}/issue")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public InvoiceView issue(@PathVariable UUID tenantId, @PathVariable UUID invoiceId) {
        return BillingOperatorCall.call(() -> invoices.issue(tenantId, invoiceId));
    }

    @PostMapping("/tenants/{tenantId}/invoices/{invoiceId}/adjustments")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public InvoiceView adjust(@PathVariable UUID tenantId, @PathVariable UUID invoiceId,
            @RequestBody CorrectionInput body) {
        return BillingOperatorCall.call(() -> invoices.adjust(tenantId, invoiceId, body));
    }

    @PostMapping("/tenants/{tenantId}/invoices/{invoiceId}/replacement")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public InvoiceView replace(@PathVariable UUID tenantId, @PathVariable UUID invoiceId,
            @RequestBody CorrectionInput body) {
        return BillingOperatorCall.call(() -> invoices.replace(tenantId, invoiceId, body));
    }

    /** The month-start invoice run on demand (the nightly job runs it on the 1st). */
    @PostMapping("/invoice-runs")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public RunReport run(@RequestBody(required = false) Day body) {
        LocalDate day = body == null || body.day() == null ? LocalDate.now().withDayOfMonth(1) : body.day();
        return BillingOperatorCall.call(() -> jobs.invoiceRun(day));
    }

    @GetMapping("/tenants/{tenantId}/profile")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public ProfileView profile(@PathVariable UUID tenantId) {
        return BillingOperatorCall.call(() -> profiles.get(tenantId));
    }

    @PutMapping("/tenants/{tenantId}/profile")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public ProfileView saveProfile(@PathVariable UUID tenantId, @RequestBody ProfileInput body) {
        return BillingOperatorCall.call(() -> profiles.save(tenantId, body));
    }
}
