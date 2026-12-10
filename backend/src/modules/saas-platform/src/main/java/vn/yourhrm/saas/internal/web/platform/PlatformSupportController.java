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

    PlatformSupportController(SupportGrantService grants, OperatorAccessLogService accessLog) {
        this.grants = grants;
        this.accessLog = accessLog;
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
}
