package vn.yourhrm.saas.internal.web.billing;

import vn.yourhrm.shared.common.time.BusinessClock;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.billing.UsageMeteringService;
import vn.yourhrm.saas.internal.application.billing.UsageMeteringService.MeteringReport;
import vn.yourhrm.saas.internal.application.billing.UsageMeteringService.UsageSummary;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Usage metering of the back-office (BR-SAAS-013): any tenant's month, and a metering run on demand. */
@RestController
@RequestMapping("/api/v1/platform/billing/usage")
class PlatformBillingController {

    record Day(LocalDate day) {
    }

    private final UsageMeteringService metering;

    PlatformBillingController(UsageMeteringService metering) {
        this.metering = metering;
    }

    @GetMapping("/tenants/{tenantId}")
    @RequiresPlatformRole({COMMERCIAL_ADMIN, PLATFORM_OPS})
    public UsageSummary usage(@PathVariable UUID tenantId, @RequestParam YearMonth month) {
        return BillingOperatorCall.call(() -> metering.of(tenantId, month));
    }

    /** Measures one day for every live tenant (the nightly job does yesterday). */
    @PostMapping("/metering-runs")
    @RequiresPlatformRole(PLATFORM_OPS)
    public MeteringReport meter(@RequestBody(required = false) Day body) {
        LocalDate day = body == null || body.day() == null ? LocalDate.now(BusinessClock.VIETNAM).minusDays(1) : body.day();
        return BillingOperatorCall.call(() -> metering.meterDay(day));
    }
}
