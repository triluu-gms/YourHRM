package vn.yourhrm.saas.internal.web.whitelabel;

import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelService;
import vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelService.BrandingRequest;
import vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelService.CustomDomainRequest;
import vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelService.EffectiveBranding;
import vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelService.SenderDomainRequest;
import vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelService.SettingsView;
import vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelSettings;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * White-label (BR-SAAS-029) and custom domain (BR-SAAS-030) of the tenant: the branding every signed-in user sees,
 * and the admin settings (branding, sender domain, custom host name) behind the add-ons.
 */
@RestController
@RequestMapping("/api/v1/saas")
class WhiteLabelController {

    private final WhiteLabelService service;

    WhiteLabelController(WhiteLabelService service) {
        this.service = service;
    }

    @GetMapping("/branding")
    @PublicEndpoint(reason = "Every signed-in user of the tenant sees its branding (name, colour, logo version)")
    public EffectiveBranding branding() {
        return service.effective();
    }

    @GetMapping("/branding/logo")
    @PublicEndpoint(reason = "The tenant's logo shown to every signed-in user of the tenant")
    public ResponseEntity<byte[]> logo() {
        return service.logo()
                .map(l -> ResponseEntity.ok().contentType(MediaType.parseMediaType(l.mediaType()))
                        .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePrivate())
                        .eTag(l.sha256()).header("X-Content-Type-Options", "nosniff").body(l.content()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/white-label")
    @RequiresPermission(value = SaasPermissions.WHITE_LABEL_VIEW, tenantWide = true)
    public SettingsView settings() {
        return service.settings();
    }

    @PutMapping("/white-label/branding")
    @RequiresPermission(value = SaasPermissions.WHITE_LABEL_UPDATE, tenantWide = true)
    @Entitled(WhiteLabelSettings.WHITE_LABEL)
    public SettingsView saveBranding(@RequestBody BrandingRequest body) {
        return service.saveBranding(body);
    }

    @PutMapping(path = "/white-label/branding/logo", consumes = {MediaType.IMAGE_PNG_VALUE,
            MediaType.IMAGE_JPEG_VALUE, "image/webp", MediaType.APPLICATION_OCTET_STREAM_VALUE})
    @RequiresPermission(value = SaasPermissions.WHITE_LABEL_UPDATE, tenantWide = true)
    @Entitled(WhiteLabelSettings.WHITE_LABEL)
    public SettingsView setLogo(@RequestBody byte[] body) {
        return service.setLogo(body);
    }

    @DeleteMapping("/white-label/branding/logo")
    @RequiresPermission(value = SaasPermissions.WHITE_LABEL_UPDATE, tenantWide = true)
    @Entitled(WhiteLabelSettings.WHITE_LABEL)
    public SettingsView removeLogo() {
        return service.removeLogo();
    }

    /** Back to the YourHRM look; allowed after the add-on ended too (nothing new is applied). */
    @DeleteMapping("/white-label/branding")
    @RequiresPermission(value = SaasPermissions.WHITE_LABEL_UPDATE, tenantWide = true)
    public SettingsView resetBranding() {
        return service.resetBranding();
    }

    @PutMapping("/white-label/sender-domain")
    @RequiresPermission(value = SaasPermissions.WHITE_LABEL_UPDATE, tenantWide = true)
    @Entitled(WhiteLabelSettings.WHITE_LABEL)
    @BlockedDuringImpersonation("DOMAIN")
    public SettingsView setSenderDomain(@RequestBody SenderDomainRequest body) {
        return service.setSenderDomain(body);
    }

    @PostMapping("/white-label/sender-domain/check")
    @RequiresPermission(value = SaasPermissions.WHITE_LABEL_UPDATE, tenantWide = true)
    @Entitled(WhiteLabelSettings.WHITE_LABEL)
    public SettingsView checkSenderDomain() {
        return service.checkSenderDomain();
    }

    @DeleteMapping("/white-label/sender-domain")
    @RequiresPermission(value = SaasPermissions.WHITE_LABEL_UPDATE, tenantWide = true)
    @BlockedDuringImpersonation("DOMAIN")
    public SettingsView removeSenderDomain() {
        return service.removeSenderDomain();
    }

    @PutMapping("/white-label/custom-domain")
    @RequiresPermission(value = SaasPermissions.WHITE_LABEL_UPDATE, tenantWide = true)
    @Entitled(WhiteLabelSettings.CUSTOM_DOMAIN)
    @BlockedDuringImpersonation("DOMAIN")
    public SettingsView setCustomDomain(@RequestBody CustomDomainRequest body) {
        return service.setCustomDomain(body);
    }

    @PostMapping("/white-label/custom-domain/check")
    @RequiresPermission(value = SaasPermissions.WHITE_LABEL_UPDATE, tenantWide = true)
    @Entitled(WhiteLabelSettings.CUSTOM_DOMAIN)
    public SettingsView checkCustomDomain() {
        return service.checkCustomDomain();
    }

    @DeleteMapping("/white-label/custom-domain")
    @RequiresPermission(value = SaasPermissions.WHITE_LABEL_UPDATE, tenantWide = true)
    @BlockedDuringImpersonation("DOMAIN")
    public SettingsView removeCustomDomain() {
        return service.removeCustomDomain();
    }
}
