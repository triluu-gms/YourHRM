package vn.yourhrm.saas.internal.web.billing;

import java.time.YearMonth;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.billing.UsageMeteringService;
import vn.yourhrm.saas.internal.application.billing.UsageMeteringService.UsageSummary;
import vn.yourhrm.shared.auth.api.AllowedWhileSuspended;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** The Tenant Owner's billing pages: metered usage (BR-SAAS-013). */
@RestController
@RequestMapping("/api/v1/saas/billing")
class TenantBillingController {

    private final UsageMeteringService metering;

    TenantBillingController(UsageMeteringService metering) {
        this.metering = metering;
    }

    @GetMapping("/usage")
    @RequiresPermission(value = SaasPermissions.BILLING_VIEW, tenantWide = true)
    @AllowedWhileSuspended(reason = "The owner of a suspended tenant sees what is billed in order to settle it")
    public UsageSummary usage(@RequestParam YearMonth month) {
        return metering.own(month);
    }
}
