package vn.yourhrm.saas.internal.web.support;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.support.OperatorAccessLogService;
import vn.yourhrm.saas.internal.application.support.OperatorAccessLogService.Entry;
import vn.yourhrm.saas.internal.application.support.SupportGrantService;
import vn.yourhrm.saas.internal.application.support.SupportGrantService.GrantView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The tenant's oversight of platform support access (BR-SAAS-033/037, US-SAAS-016/019): its support grants (approval
 * happens in the Core workflow inbox, process type {@code saas.SUPPORT_GRANT}), revocation, and the operator access
 * log with Excel export.
 */
@RestController
@RequestMapping("/api/v1/saas")
class SupportAccessController {

    private static final MediaType XLSX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final SupportGrantService grants;
    private final OperatorAccessLogService accessLog;

    SupportAccessController(SupportGrantService grants, OperatorAccessLogService accessLog) {
        this.grants = grants;
        this.accessLog = accessLog;
    }

    @GetMapping("/support-grants")
    @RequiresPermission(value = SaasPermissions.SUPPORT_GRANT_VIEW, tenantWide = true)
    public List<GrantView> list(@RequestParam(required = false) String status) {
        return grants.ofTenant(status);
    }

    @GetMapping("/support-grants/{id}")
    @RequiresPermission(value = SaasPermissions.SUPPORT_GRANT_VIEW, tenantWide = true)
    public GrantView one(@PathVariable UUID id) {
        return grants.ofTenant(id);
    }

    @PostMapping("/support-grants/{id}/revoke")
    @RequiresPermission(value = SaasPermissions.SUPPORT_GRANT_REVOKE, tenantWide = true)
    public GrantView revoke(@PathVariable UUID id) {
        return grants.revoke(id);
    }

    @GetMapping("/operator-access-log")
    @RequiresPermission(value = SaasPermissions.OPERATOR_ACCESS_LOG_VIEW, tenantWide = true)
    public List<Entry> log(@RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
            @RequestParam(required = false) UUID operatorId, @RequestParam(required = false) UUID supportGrantId,
            @RequestParam(required = false) String action, @RequestParam(required = false) Integer limit) {
        return accessLog.ofTenant(from, to, operatorId, supportGrantId, action, limit);
    }

    @GetMapping("/operator-access-log/export")
    @RequiresPermission(value = SaasPermissions.OPERATOR_ACCESS_LOG_EXPORT, tenantWide = true)
    public ResponseEntity<byte[]> export(@RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to, @RequestParam(required = false) UUID operatorId,
            @RequestParam(required = false) UUID supportGrantId, @RequestParam(required = false) String action,
            @RequestParam(defaultValue = "vi") String lang) {
        byte[] file = accessLog.exportXlsx(from, to, operatorId, supportGrantId, action, "en".equalsIgnoreCase(lang));
        return ResponseEntity.ok().contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"operator-access-log.xlsx\"")
                .body(file);
    }
}
