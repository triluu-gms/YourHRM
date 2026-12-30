package vn.yourhrm.saas.internal.web.lifecycle;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportService;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportService.Link;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportService.Passphrase;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.ExportRow;
import vn.yourhrm.saas.internal.infra.lifecycle.OffboardingStore;
import vn.yourhrm.saas.internal.infra.lifecycle.OffboardingStore.OwnTenant;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.shared.auth.api.AllowedWhileSuspended;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Offboarding for the tenant (P8, BR-SAAS-018): the state and purge date, the full exports, and for the Tenant Owner
 * the export request, the download link and the archive passphrase. The owner's export stays open while the tenant is
 * suspended or terminating (suspension allow-list, BR-SAAS-017).
 */
@RestController("saasOffboardingController")
@RequestMapping("/api/v1/saas/offboarding")
class OffboardingController {

    record Overview(String state, Instant purgeDueAt, Instant purgedAt, boolean owner, List<ExportRow> exports) {
    }

    record ExportRequest(String reason) {
    }

    private final TenantExportService exports;
    private final OffboardingStore store;

    OffboardingController(TenantExportService exports, OffboardingStore store) {
        this.exports = exports;
        this.store = store;
    }

    @GetMapping
    @RequiresPermission(SaasPermissions.OFFBOARDING_VIEW)
    @AllowedWhileSuspended(reason = "owner data export")
    @SaasTransactional(readOnly = true)
    public Overview overview() {
        OwnTenant t = store.ownTenant().orElseThrow(() -> ApiException.notFound("tenant",
                TenantContext.current().tenantId()));
        String identity = TenantContext.current().identityId();
        boolean owner = t.ownerIdentityId() != null && identity != null
                && t.ownerIdentityId().toString().equalsIgnoreCase(identity);
        return new Overview(t.state(), t.purgeDueAt(), t.purgedAt(), owner, store.exports());
    }

    @BlockedDuringImpersonation("EXPORT")
    @PostMapping("/exports")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @RequiresPermission(SaasPermissions.TENANT_EXPORT)
    @AllowedWhileSuspended(reason = "owner data export")
    public ExportRow request(@RequestBody(required = false) ExportRequest body) {
        return exports.requestAsOwner(body == null ? null : body.reason());
    }

    @BlockedDuringImpersonation("EXPORT")
    @GetMapping("/exports/{id}/link")
    @RequiresPermission(SaasPermissions.TENANT_EXPORT)
    @AllowedWhileSuspended(reason = "owner data export")
    public Link link(@PathVariable UUID id) {
        return exports.linkAsOwner(id);
    }

    @BlockedDuringImpersonation("EXPORT")
    @GetMapping("/exports/{id}/passphrase")
    @RequiresPermission(SaasPermissions.TENANT_EXPORT)
    @AllowedWhileSuspended(reason = "owner data export")
    public Passphrase passphrase(@PathVariable UUID id) {
        return exports.passphraseAsOwner(id);
    }
}
