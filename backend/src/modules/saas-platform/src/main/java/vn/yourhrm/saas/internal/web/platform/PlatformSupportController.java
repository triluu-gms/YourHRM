package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SECURITY_OFFICER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SUPPORT_AGENT;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.support.BreakGlassService;
import vn.yourhrm.saas.internal.application.support.BreakGlassService.BreakGlassRequest;
import vn.yourhrm.saas.internal.application.support.BreakGlassService.RequestView;
import vn.yourhrm.saas.internal.application.support.ImpersonationService;
import vn.yourhrm.saas.internal.application.support.ImpersonationService.SessionView;
import vn.yourhrm.saas.internal.application.support.ImpersonationService.StartRequest;
import vn.yourhrm.saas.internal.application.support.OperatorAccessLogService;
import vn.yourhrm.saas.internal.application.support.OperatorAccessLogService.BreakGlass;
import vn.yourhrm.saas.internal.application.support.OperatorAccessLogService.Entry;
import vn.yourhrm.saas.internal.application.support.SupportGrantService;
import vn.yourhrm.saas.internal.application.support.SupportGrantService.GrantRequest;
import vn.yourhrm.saas.internal.application.support.SupportGrantService.GrantView;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/**
 * Support access, operator side (BR-SAAS-033/036, US-SAAS-016): request a grant from a tenant, follow its decision,
 * end it early or withdraw it; record a (manual, two-person) break-glass access.
 */
@RestController
@RequestMapping("/api/v1/platform/support")
class PlatformSupportController {

    private final SupportGrantService grants;
    private final OperatorAccessLogService accessLog;
    private final BreakGlassService breakGlass;
    private final ImpersonationService impersonation;

    PlatformSupportController(SupportGrantService grants, OperatorAccessLogService accessLog,
            BreakGlassService breakGlass, ImpersonationService impersonation) {
        this.grants = grants;
        this.accessLog = accessLog;
        this.breakGlass = breakGlass;
        this.impersonation = impersonation;
    }

    // ----------------------------------------------------------------- "view as user" in a grant (BR-SAAS-035)

    @GetMapping("/grants/{tenantId}/{grantId}/impersonation")
    @RequiresPlatformRole(SUPPORT_AGENT)
    public List<SessionView> impersonations(@PathVariable UUID tenantId, @PathVariable UUID grantId) {
        return OperatorCall.call(() -> impersonation.list(tenantId, grantId));
    }

    @PostMapping("/grants/{tenantId}/{grantId}/impersonation")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(SUPPORT_AGENT)
    public SessionView startImpersonation(@PathVariable UUID tenantId, @PathVariable UUID grantId,
            @RequestBody StartRequest body) {
        String name = OperatorName.current();
        return OperatorCall.call(() -> impersonation.start(tenantId, grantId, body, name));
    }

    @PostMapping("/grants/{tenantId}/{grantId}/impersonation/end")
    @RequiresPlatformRole(SUPPORT_AGENT)
    public SessionView endImpersonation(@PathVariable UUID tenantId, @PathVariable UUID grantId) {
        return OperatorCall.call(() -> impersonation.end(tenantId, grantId));
    }

    /** Decision body of a break-glass request (approve / reject). */
    public record Decision(String note) {
    }

    @PostMapping("/grants")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(SUPPORT_AGENT)
    public GrantView request(@RequestBody GrantRequest body) {
        String name = OperatorName.current();
        return OperatorCall.call(() -> grants.request(body, name));
    }

    @GetMapping("/grants")
    @RequiresPlatformRole(SUPPORT_AGENT)
    public List<GrantView> mine(@RequestParam(required = false) UUID tenantId,
            @RequestParam(required = false) String status) {
        return OperatorCall.call(() -> grants.mine(tenantId, status));
    }

    @GetMapping("/grants/{tenantId}/{grantId}")
    @RequiresPlatformRole(SUPPORT_AGENT)
    public GrantView one(@PathVariable UUID tenantId, @PathVariable UUID grantId) {
        return OperatorCall.call(() -> grants.mineOne(tenantId, grantId));
    }

    @PostMapping("/grants/{tenantId}/{grantId}/end")
    @RequiresPlatformRole(SUPPORT_AGENT)
    public GrantView end(@PathVariable UUID tenantId, @PathVariable UUID grantId) {
        return OperatorCall.call(() -> grants.endByOperator(tenantId, grantId));
    }

    @PostMapping("/break-glass")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole({PLATFORM_OPS, SECURITY_OFFICER})
    public List<Entry> breakGlass(@RequestBody BreakGlass body) {
        String name = OperatorName.current();
        return OperatorCall.call(() -> accessLog.recordBreakGlass(body, name));
    }

    // --------------------------------------------------------------- automated two-person break-glass (BR-SAAS-036)

    @PostMapping("/break-glass/requests")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(PLATFORM_OPS)
    public RequestView requestBreakGlass(@RequestBody BreakGlassRequest body) {
        String name = OperatorName.current();
        return OperatorCall.call(() -> breakGlass.request(body, name));
    }

    @GetMapping("/break-glass/requests")
    @RequiresPlatformRole({PLATFORM_OPS, SECURITY_OFFICER})
    public List<RequestView> breakGlassRequests(@RequestParam(required = false) String status) {
        return OperatorCall.call(() -> breakGlass.list(status));
    }

    @GetMapping("/break-glass/requests/{id}")
    @RequiresPlatformRole({PLATFORM_OPS, SECURITY_OFFICER})
    public RequestView breakGlassRequest(@PathVariable UUID id) {
        return OperatorCall.call(() -> breakGlass.one(id));
    }

    @PostMapping("/break-glass/requests/{id}/approve")
    @RequiresPlatformRole({PLATFORM_OPS, SECURITY_OFFICER})
    public RequestView approveBreakGlass(@PathVariable UUID id, @RequestBody(required = false) Decision body) {
        String name = OperatorName.current();
        return OperatorCall.call(() -> breakGlass.approve(id, body == null ? null : body.note(), name));
    }

    @PostMapping("/break-glass/requests/{id}/reject")
    @RequiresPlatformRole({PLATFORM_OPS, SECURITY_OFFICER})
    public RequestView rejectBreakGlass(@PathVariable UUID id, @RequestBody(required = false) Decision body) {
        String name = OperatorName.current();
        return OperatorCall.call(() -> breakGlass.reject(id, body == null ? null : body.note(), name));
    }

    /** D-dev3-04: the SECURITY_OFFICER's post-review of an access approved without one (note required). */
    @PostMapping("/break-glass/requests/{id}/review")
    @RequiresPlatformRole(SECURITY_OFFICER)
    public RequestView reviewBreakGlass(@PathVariable UUID id, @RequestBody(required = false) Decision body) {
        String name = OperatorName.current();
        return OperatorCall.call(() -> breakGlass.review(id, body == null ? null : body.note(), name));
    }

    @PostMapping("/break-glass/requests/{id}/cancel")
    @RequiresPlatformRole(PLATFORM_OPS)
    public RequestView cancelBreakGlass(@PathVariable UUID id) {
        return OperatorCall.call(() -> breakGlass.cancel(id));
    }

    @PostMapping("/break-glass/requests/{id}/end")
    @RequiresPlatformRole({PLATFORM_OPS, SECURITY_OFFICER})
    public RequestView endBreakGlass(@PathVariable UUID id) {
        return OperatorCall.call(() -> breakGlass.end(id));
    }
}
