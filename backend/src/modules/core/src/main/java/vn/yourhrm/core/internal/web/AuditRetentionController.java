package vn.yourhrm.core.internal.web;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.AuditRetentionService;
import vn.yourhrm.core.internal.application.AuditRetentionService.Policy;
import vn.yourhrm.core.internal.application.AuditRetentionService.PurgeLogEntry;
import vn.yourhrm.core.internal.application.AuditVerificationQueries;
import vn.yourhrm.core.internal.application.AuditVerificationQueries.VerificationView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Audit chain verification reports (US-CORE-092) and audit retention per category (BR-CORE-094). Tenant-wide
 * grants only: the audit covers the whole tenant.
 */
@RestController
@RequestMapping("/api/v1/core/audit")
class AuditRetentionController {

    record RetentionUpdate(Integer years) {
    }

    private final AuditVerificationQueries verifications;
    private final AuditRetentionService retention;

    AuditRetentionController(AuditVerificationQueries verifications, AuditRetentionService retention) {
        this.verifications = verifications;
        this.retention = retention;
    }

    @GetMapping("/chain/verifications")
    @RequiresPermission(value = CorePermissions.AUDIT_VIEW, tenantWide = true)
    public List<VerificationView> verifications(@RequestParam(required = false) Boolean intact,
            @RequestParam(defaultValue = "50") int limit) {
        return verifications.list(intact, limit);
    }

    @GetMapping("/chain/verifications/{id}")
    @RequiresPermission(value = CorePermissions.AUDIT_VIEW, tenantWide = true)
    public VerificationView verification(@PathVariable UUID id) {
        return verifications.get(id);
    }

    @GetMapping("/retention")
    @RequiresPermission(value = CorePermissions.AUDIT_RETENTION_VIEW, tenantWide = true)
    public List<Policy> retention() {
        return retention.policies();
    }

    @PutMapping("/retention/{category}")
    @RequiresPermission(value = CorePermissions.AUDIT_RETENTION_UPDATE, tenantWide = true)
    public Policy update(@PathVariable String category, @RequestBody RetentionUpdate body) {
        if (body == null || body.years() == null) {
            throw vn.yourhrm.shared.common.error.ApiException.unprocessable("invalid-years", "years is required");
        }
        return retention.update(category, body.years());
    }

    @GetMapping("/retention/purges")
    @RequiresPermission(value = CorePermissions.AUDIT_RETENTION_VIEW, tenantWide = true)
    public List<PurgeLogEntry> purges() {
        return retention.purgeLog();
    }
}
