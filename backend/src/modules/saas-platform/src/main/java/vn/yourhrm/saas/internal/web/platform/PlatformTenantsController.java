package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;

import java.time.LocalDate;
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
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService.AddModule;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService.AssignSubscription;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService.GrantEntitlement;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService.TenantCommercialView;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService.UsageReport;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.PlanVersion;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Subscriptions and entitlements of tenants, operator back-office (BR-SAAS-005/008/011/091). */
@RestController
@RequestMapping("/api/v1/platform/commercial")
class PlatformTenantsController {

    record EndEntitlement(LocalDate validTo) {
    }

    record EndModule(LocalDate lastDay) {
    }

    private final CommercialAdminService commercial;

    PlatformTenantsController(CommercialAdminService commercial) {
        this.commercial = commercial;
    }

    @GetMapping("/plans")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public List<PlanVersion> plans() {
        return OperatorCall.call(commercial::plans);
    }

    @GetMapping("/tenants/{tenantId}")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public TenantCommercialView tenant(@PathVariable UUID tenantId) {
        return OperatorCall.call(() -> commercial.tenant(tenantId));
    }

    @GetMapping("/tenants/{tenantId}/usage")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public UsageReport usage(@PathVariable UUID tenantId, @RequestParam YearMonth month) {
        return OperatorCall.call(() -> commercial.usage(tenantId, month));
    }

    @PostMapping("/tenants/{tenantId}/subscriptions")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public TenantCommercialView assign(@PathVariable UUID tenantId, @RequestBody AssignSubscription body) {
        return OperatorCall.call(() -> commercial.assign(tenantId, body));
    }

    @PostMapping("/tenants/{tenantId}/entitlements")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public TenantCommercialView grant(@PathVariable UUID tenantId, @RequestBody GrantEntitlement body) {
        return OperatorCall.call(() -> commercial.grant(tenantId, body));
    }

    @PostMapping("/tenants/{tenantId}/entitlements/{entitlementId}/end")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public TenantCommercialView end(@PathVariable UUID tenantId, @PathVariable UUID entitlementId,
            @RequestBody EndEntitlement body) {
        return OperatorCall.call(() -> commercial.end(tenantId, entitlementId, body == null ? null : body.validTo()));
    }

    /** US-SAAS-007: subscribe one module (or add-on) with its own dates, price and committed seats. */
    @PostMapping("/tenants/{tenantId}/modules")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public TenantCommercialView addModule(@PathVariable UUID tenantId, @RequestBody AddModule body) {
        return OperatorCall.call(() -> commercial.addModule(tenantId, body));
    }

    /** US-SAAS-007: end a module on its last day; its data stays (read-only), nothing is deleted. */
    @PostMapping("/tenants/{tenantId}/modules/{itemId}/end")
    @RequiresPlatformRole(COMMERCIAL_ADMIN)
    public TenantCommercialView endModule(@PathVariable UUID tenantId, @PathVariable UUID itemId,
            @RequestBody EndModule body) {
        return OperatorCall.call(() -> commercial.endModule(tenantId, itemId, body == null ? null : body.lastDay()));
    }
}
