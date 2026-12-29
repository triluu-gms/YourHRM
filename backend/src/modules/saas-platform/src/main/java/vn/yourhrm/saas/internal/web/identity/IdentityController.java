package vn.yourhrm.saas.internal.web.identity;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.identity.EssActivationService;
import vn.yourhrm.saas.internal.application.identity.EssActivationService.BatchResult;
import vn.yourhrm.saas.internal.application.identity.EssActivationService.Item;
import vn.yourhrm.saas.internal.application.identity.IdentityAccessService;
import vn.yourhrm.saas.internal.application.identity.IdentityLinkService;
import vn.yourhrm.saas.internal.application.identity.IdentityAccessService.MyIdentity;
import vn.yourhrm.saas.internal.application.identity.IdentityAccessService.LogoutResult;
import vn.yourhrm.saas.internal.application.identity.IdentityAccessService.PolicyView;
import vn.yourhrm.saas.internal.application.identity.IdentityAccessService.TenantLogoutResult;
import vn.yourhrm.saas.internal.application.identity.IdentitySyncService.Enforcement;
import vn.yourhrm.saas.internal.application.identity.SecurityReportService;
import vn.yourhrm.saas.internal.application.identity.SsoJitLinkService;
import vn.yourhrm.saas.internal.application.identity.SsoService;
import vn.yourhrm.saas.internal.application.identity.SecurityReportService.Report;
import vn.yourhrm.saas.internal.domain.identity.IdentityPolicy;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Identity and access as the tenant sees it (EP-SAAS-04, US-SAAS-022..029). Credentials, MFA and sessions stay in
 * Keycloak (ADR-0005); these endpoints set the tenant's policy, drive Keycloak through the identity-provider SPI and
 * report on it.
 */
@RestController
@RequestMapping("/api/v1/saas/identity")
class IdentityController {

    record ActivationRequest(List<UUID> userAccountIds) {
    }

    private final IdentityAccessService access;
    private final EssActivationService activations;
    private final SecurityReportService reports;
    private final SsoService sso;
    private final IdentityLinkService links;
    private final SsoJitLinkService ssoLinks;

    IdentityController(IdentityAccessService access, EssActivationService activations, SecurityReportService reports,
            SsoService sso, IdentityLinkService links, SsoJitLinkService ssoLinks) {
        this.ssoLinks = ssoLinks;
        this.links = links;
        this.access = access;
        this.activations = activations;
        this.reports = reports;
        this.sso = sso;
    }

    // ------------------------------------------------------------------ SSO (BR-SAAS-040/041); changes need step-up

    @GetMapping("/sso/connections")
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_VIEW, tenantWide = true)
    public List<SsoService.ConnectionView> ssoConnections() {
        return sso.list();
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/sso/connections")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_UPDATE, tenantWide = true)
    public SsoService.ConnectionView createSsoConnection(@RequestBody SsoService.ConnectionRequest body) {
        return sso.create(body);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PutMapping("/sso/connections/{id}")
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_UPDATE, tenantWide = true)
    public SsoService.ConnectionView updateSsoConnection(@PathVariable UUID id, @RequestParam int version,
            @RequestBody SsoService.ConnectionRequest body) {
        return sso.update(id, version, body);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/sso/connections/{id}/push")
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_UPDATE, tenantWide = true)
    public SsoService.ConnectionView pushSsoConnection(@PathVariable UUID id) {
        return sso.push(id);
    }

    /** D-dev3-11: a Tenant Admin removes a user's SSO link (the user cannot). */
    @BlockedDuringImpersonation("CREDENTIAL")
    @DeleteMapping("/sso/connections/{id}/links/{userAccountId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_UPDATE, tenantWide = true)
    public void removeSsoLink(@PathVariable UUID id, @PathVariable UUID userAccountId) {
        ssoLinks.removeLink(id, userAccountId);
    }

    /** D-dev3-09: the admin just signed in through the connection (token claim {@code identity_provider}). */
    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/sso/connections/{id}/test-login")
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_UPDATE, tenantWide = true)
    public SsoService.ConnectionView recordSsoTestLogin(@PathVariable UUID id) {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        String broker = auth instanceof org.springframework.security.oauth2.server.resource.authentication
                .JwtAuthenticationToken t ? t.getToken().getClaimAsString("identity_provider") : null;
        return sso.recordTestLogin(id, broker);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @DeleteMapping("/sso/connections/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_UPDATE, tenantWide = true)
    public void deleteSsoConnection(@PathVariable UUID id) {
        sso.delete(id);
    }

    @GetMapping("/sso/policy")
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_VIEW, tenantWide = true)
    public SsoService.PolicyView ssoPolicy() {
        return sso.policy();
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PutMapping("/sso/policy")
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_UPDATE, tenantWide = true)
    public SsoService.PolicyView updateSsoPolicy(@RequestBody SsoService.PolicyRequest body) {
        return sso.updatePolicy(body);
    }

    // ------------------------------------------------------------------ policy (US-SAAS-022 / 024 / 025)

    @GetMapping("/policy")
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_VIEW, tenantWide = true)
    public PolicyView policy() {
        return access.policy();
    }

    /** Replaces the policy; {@code version} is the version read (0 while the tenant still runs on the defaults). */
    @BlockedDuringImpersonation("PASSWORD_MFA")
    @PutMapping("/policy")
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_UPDATE, tenantWide = true)
    public PolicyView updatePolicy(@RequestParam int version, @RequestBody IdentityPolicy policy) {
        return access.update(policy, version);
    }

    @PostMapping("/policy/push")
    @RequiresPermission(value = SaasPermissions.IDENTITY_POLICY_UPDATE, tenantWide = true)
    public PolicyView pushPolicy() {
        return access.push();
    }

    // ------------------------------------------------------------------ sessions (US-SAAS-025)

    @PostMapping("/users/{userAccountId}/logout")
    @RequiresPermission(value = SaasPermissions.USER_SESSION_REVOKE, tenantWide = true)
    public LogoutResult forceLogout(@PathVariable UUID userAccountId) {
        return access.forceLogout(userAccountId);
    }

    @PostMapping("/sessions/logout-all")
    @RequiresPermission(value = SaasPermissions.USER_SESSION_REVOKE, tenantWide = true)
    public TenantLogoutResult forceLogoutTenant() {
        return access.forceLogoutTenant();
    }

    @GetMapping("/me")
    @PublicEndpoint(reason = "Every signed-in user sees the security state of their own account (US-SAAS-054)")
    public MyIdentity me() {
        return access.me();
    }

    @DeleteMapping("/me/sessions/{sessionId}")
    @PublicEndpoint(reason = "Every signed-in user may end one of their own sessions (US-SAAS-025/054)")
    public MyIdentity endMySession(@PathVariable String sessionId) {
        return access.endMySession(sessionId);
    }

    // ------------------------------------------------------------------ accounts in several tenants (BR-SAAS-044)

    /** A link must be the person's own act; a plain body with the code. */
    public record LinkRedeem(String code) {
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/me/links/code")
    @PublicEndpoint(reason = "A signed-in user asks for a one-time code to link this account to their other tenant account")
    public IdentityLinkService.LinkCode linkCode() {
        return links.offer();
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/me/links")
    @ResponseStatus(HttpStatus.CREATED)
    @PublicEndpoint(reason = "A signed-in user links their account in another tenant by its one-time code (step-up)")
    public IdentityLinkService.LinkView link(@RequestBody LinkRedeem body) {
        return links.redeem(body == null ? null : body.code());
    }

    @GetMapping("/me/links")
    @PublicEndpoint(reason = "A signed-in user sees the links of their own identity")
    public List<IdentityLinkService.LinkView> myLinks() {
        return links.links();
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @DeleteMapping("/me/links/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PublicEndpoint(reason = "A signed-in user unlinks one of their own accounts (step-up)")
    public void unlink(@PathVariable UUID id) {
        links.unlink(id);
    }

    @GetMapping("/me/tenants")
    @PublicEndpoint(reason = "A signed-in user sees the tenants they can switch between")
    public List<IdentityLinkService.TenantChoice> myTenants() {
        return links.tenants();
    }

    @PostMapping("/me/logout-everywhere")
    @PublicEndpoint(reason = "Every signed-in user may end their own sessions on every device (US-SAAS-025)")
    public LogoutResult logoutEverywhere() {
        return access.logoutEverywhere();
    }

    // ------------------------------------------------------------------ MFA (US-SAAS-023 / 024)

    @BlockedDuringImpersonation("PASSWORD_MFA")
    @PostMapping("/users/{userAccountId}/mfa/reset")
    @RequiresPermission(value = SaasPermissions.USER_MFA_RESET, tenantWide = true)
    public void resetMfa(@PathVariable UUID userAccountId) {
        access.resetMfa(userAccountId);
    }

    @BlockedDuringImpersonation("PASSWORD_MFA")
    @PostMapping("/mfa/enforce")
    @RequiresPermission(value = SaasPermissions.USER_MFA_RESET, tenantWide = true)
    public Enforcement enforceMfa() {
        return access.enforceMfa();
    }

    // ------------------------------------------------------------------ ESS activation (US-SAAS-028)

    @PostMapping("/ess-activations")
    @RequiresPermission(value = SaasPermissions.ESS_ACTIVATION_EXECUTE, tenantWide = true)
    public BatchResult activate(@RequestBody ActivationRequest request) {
        return activations.activate(request.userAccountIds());
    }

    @PostMapping("/ess-activations/{userAccountId}/resend")
    @RequiresPermission(value = SaasPermissions.ESS_ACTIVATION_EXECUTE, tenantWide = true)
    public Item resend(@PathVariable UUID userAccountId) {
        return activations.resend(userAccountId);
    }

    @GetMapping("/ess-activations")
    @RequiresPermission(value = SaasPermissions.ESS_ACTIVATION_VIEW, tenantWide = true)
    public List<Item> activations(@RequestParam(required = false) UUID batchId,
            @RequestParam(required = false) String status) {
        return activations.list(batchId, status);
    }

    /** Employees without e-mail: no ESS in Phase 1, they get a printed payslip (R3-05). */
    @GetMapping("/ess-activations/without-email")
    @RequiresPermission(value = SaasPermissions.ESS_ACTIVATION_VIEW, tenantWide = true)
    public List<Item> withoutEmail() {
        return activations.withoutEmail();
    }

    // ------------------------------------------------------------------ report (US-SAAS-029)

    @GetMapping("/security-report")
    @RequiresPermission(value = SaasPermissions.SECURITY_REPORT_VIEW, tenantWide = true)
    public Report report(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return reports.report(from, to);
    }

    @BlockedDuringImpersonation("EXPORT")
    @GetMapping("/security-report.csv")
    @RequiresPermission(value = SaasPermissions.SECURITY_REPORT_EXPORT, tenantWide = true)
    public ResponseEntity<byte[]> export(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"security-report.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(reports.csv(from, to).getBytes(StandardCharsets.UTF_8));
    }
}
