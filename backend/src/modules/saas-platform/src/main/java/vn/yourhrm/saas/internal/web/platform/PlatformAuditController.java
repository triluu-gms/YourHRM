package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.SECURITY_OFFICER;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit.EventView;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit.Verification;
import vn.yourhrm.saas.internal.application.support.OperatorAccessLogService;
import vn.yourhrm.saas.internal.application.support.OperatorAccessLogService.Entry;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Platform audit chain and operator access report for the security officer (BR-SAAS-085, US-SAAS-020). */
@RestController
@RequestMapping("/api/v1/platform/audit")
class PlatformAuditController {

    private final PlatformAudit audit;
    private final OperatorAccessLogService accessLog;

    PlatformAuditController(PlatformAudit audit, OperatorAccessLogService accessLog) {
        this.audit = audit;
        this.accessLog = accessLog;
    }

    @GetMapping("/events")
    @RequiresPlatformRole(SECURITY_OFFICER)
    public List<EventView> events(@RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to, @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) UUID tenantId, @RequestParam(required = false) String action,
            @RequestParam(required = false) Integer limit) {
        return OperatorCall.call(() -> audit.events(from, to, actorId, tenantId, action, limit));
    }

    @GetMapping("/verify")
    @RequiresPlatformRole(SECURITY_OFFICER)
    public Verification verify() {
        return OperatorCall.call(audit::verify);
    }

    @GetMapping("/operator-access")
    @RequiresPlatformRole(SECURITY_OFFICER)
    public List<Entry> operatorAccess(@RequestParam(required = false) UUID tenantId,
            @RequestParam(required = false) UUID operatorId, @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to, @RequestParam(required = false) String action,
            @RequestParam(required = false) Integer limit) {
        return OperatorCall.call(() -> accessLog.report(tenantId, operatorId, from, to, action, limit));
    }
}
