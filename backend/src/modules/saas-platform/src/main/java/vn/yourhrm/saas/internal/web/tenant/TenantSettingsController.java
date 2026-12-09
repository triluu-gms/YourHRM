package vn.yourhrm.saas.internal.web.tenant;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.tenant.OwnerActivationService;
import vn.yourhrm.saas.internal.application.tenant.TenantSettingsService;
import vn.yourhrm.saas.internal.application.tenant.TenantSettingsService.TenantSettings;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.Activation;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Tenant settings (BR-SAAS-025, US-SAAS-006) and the owner's activation confirmation (US-SAAS-005). */
@RestController
@RequestMapping("/api/v1/saas/tenant")
class TenantSettingsController {

    private final TenantSettingsService settings;
    private final OwnerActivationService activations;

    TenantSettingsController(TenantSettingsService settings, OwnerActivationService activations) {
        this.settings = settings;
        this.activations = activations;
    }

    @GetMapping("/settings")
    @PublicEndpoint(reason = "Every user of the tenant needs its language, time zone and formats to render the UI")
    public TenantSettings get() {
        return settings.get();
    }

    @PutMapping("/settings")
    @RequiresPermission(value = SaasPermissions.TENANT_SETTINGS_UPDATE, tenantWide = true)
    public TenantSettings update(@RequestParam int version, @RequestBody TenantSettings body) {
        return settings.update(body, version);
    }

    @PostMapping("/owner-activation/confirm")
    @PublicEndpoint(reason = "Only the invited Tenant Owner (identity checked against the pending activation) may "
            + "confirm; no tenant permission exists before activation")
    public Activation confirmActivation() {
        return activations.confirm();
    }
}
