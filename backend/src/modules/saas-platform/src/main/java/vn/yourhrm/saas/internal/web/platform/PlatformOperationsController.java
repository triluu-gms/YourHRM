package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.mail.SaasMailService;
import vn.yourhrm.saas.internal.application.ops.QuotaService;
import vn.yourhrm.saas.internal.application.ops.QuotaService.QuotaView;
import vn.yourhrm.saas.internal.application.ops.ReleaseNoticeService;
import vn.yourhrm.saas.internal.application.toggle.FeatureToggleService;
import vn.yourhrm.saas.internal.application.toggle.FeatureToggleService.TenantToggles;
import vn.yourhrm.saas.internal.infra.ops.ReleaseNoticeStore.Notice;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Operator back-office for platform operations (EP-SAAS-10, US-SAAS-036 / 058): release rings and toggles, quotas,
 * release notes and maintenance notices, and e-mail bounces
 * (the support desk is {@link PlatformSupportController}, the initial legal-pack load {@link PlatformPackSeedController}).
 */
@RestController
@RequestMapping("/api/v1/platform/ops")
class PlatformOperationsController {

    record RingRequest(String ring, String reason) {
    }

    record QuotaRequest(Integer limit, String reason) {
    }

    record BounceRequest(String providerMessageId, String reason) {
    }

    private final FeatureToggleService toggles;
    private final QuotaService quotas;
    private final ReleaseNoticeService notices;
    private final SaasMailService mail;

    PlatformOperationsController(FeatureToggleService toggles, QuotaService quotas, ReleaseNoticeService notices,
            SaasMailService mail) {
        this.toggles = toggles;
        this.quotas = quotas;
        this.notices = notices;
        this.mail = mail;
    }

    // ---------------------------------------------------------------- rings, toggles, quotas

    @GetMapping("/tenants/{tenantId}/toggles")
    @RequiresPlatformRole(PLATFORM_OPS)
    public TenantToggles toggles(@PathVariable UUID tenantId) {
        return OperatorCall.call(() -> toggles.ofTenant(tenantId));
    }

    @PutMapping("/tenants/{tenantId}/ring")
    @RequiresPlatformRole(PLATFORM_OPS)
    public TenantToggles ring(@PathVariable UUID tenantId, @RequestBody RingRequest body) {
        return OperatorCall.call(() -> toggles.assignRing(tenantId, body.ring(), body.reason()));
    }

    @GetMapping("/tenants/{tenantId}/quotas")
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<QuotaView> quotas(@PathVariable UUID tenantId) {
        return OperatorCall.call(() -> quotas.ofTenant(tenantId));
    }

    /** {@code limit} null resets the quota to its default. */
    @PutMapping("/tenants/{tenantId}/quotas/{key}")
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<QuotaView> setQuota(@PathVariable UUID tenantId, @PathVariable String key,
            @RequestBody QuotaRequest body) {
        return OperatorCall.call(() -> quotas.set(tenantId, key, body.limit(), body.reason()));
    }

    // ---------------------------------------------------------------- notices

    @GetMapping("/notices")
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<Notice> notices() {
        return OperatorCall.call(notices::all);
    }

    @PostMapping("/notices")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(PLATFORM_OPS)
    public Notice createNotice(@RequestBody ReleaseNoticeService.Draft body) {
        return OperatorCall.call(() -> notices.create(body));
    }

    @PostMapping("/notices/{id}/publish")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Notice publishNotice(@PathVariable UUID id, @RequestBody(required = false) ReleaseNoticeService.Publish body) {
        return OperatorCall.call(() -> notices.publish(id, body));
    }

    @PostMapping("/notices/{id}/cancel")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Notice cancelNotice(@PathVariable UUID id) {
        return OperatorCall.call(() -> notices.cancel(id));
    }

    // ---------------------------------------------------------------- e-mail

    /** A bounce reported by the SMTP relay (until the relay's webhook is wired): BOUNCED here and in Core. */
    @PostMapping("/mail/bounces")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Map<String, Object> bounce(@RequestBody BounceRequest body) {
        boolean found = OperatorCall.call(() -> mail.bounced(body.providerMessageId(), body.reason()));
        if (!found) {
            throw ApiException.notFound("sent e-mail", body.providerMessageId());
        }
        return Map.of("providerMessageId", body.providerMessageId(), "status", "BOUNCED");
    }
}
