package vn.yourhrm.core.internal.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.DocumentRetentionService;
import vn.yourhrm.core.internal.application.DocumentRetentionService.DueDocument;
import vn.yourhrm.core.internal.application.DocumentRetentionService.Policy;
import vn.yourhrm.core.internal.application.DocumentRetentionService.RunResult;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Document retention and legal hold (BR-CORE-104), tenant-wide records management. */
@RestController
@RequestMapping("/api/v1/core")
class DocumentRetentionController {

    record Reason(String reason) {
    }

    record Anchor(LocalDate anchorDate) {
    }

    private final DocumentRetentionService retention;

    DocumentRetentionController(DocumentRetentionService retention) {
        this.retention = retention;
    }

    @GetMapping("/document-retention/policies")
    @RequiresPermission(value = CorePermissions.DOCUMENT_RETENTION_MANAGE, tenantWide = true)
    public List<Policy> policies() {
        return retention.policies();
    }

    @GetMapping("/document-retention/due")
    @RequiresPermission(value = CorePermissions.DOCUMENT_RETENTION_MANAGE, tenantWide = true)
    public List<DueDocument> due(@RequestParam(defaultValue = "90") int withinDays,
            @RequestParam(defaultValue = "200") int limit) {
        return retention.due(withinDays, limit);
    }

    /** Runs the tenant's retention now (the daily task does the same for every tenant). */
    @PostMapping("/document-retention/run")
    @RequiresPermission(value = CorePermissions.DOCUMENT_RETENTION_MANAGE, tenantWide = true)
    public RunResult run() {
        return retention.runTenant();
    }

    @PutMapping("/documents/{id}/retention-anchor")
    @RequiresPermission(value = CorePermissions.DOCUMENT_RETENTION_MANAGE, tenantWide = true)
    public DueDocument anchor(@PathVariable UUID id, @RequestBody Anchor body) {
        return retention.setAnchor(id, body.anchorDate());
    }

    @PutMapping("/documents/{id}/legal-hold")
    @RequiresPermission(value = CorePermissions.DOCUMENT_RETENTION_MANAGE, tenantWide = true)
    public DueDocument hold(@PathVariable UUID id, @RequestBody Reason body) {
        return retention.legalHold(id, body.reason());
    }

    @PostMapping("/documents/{id}/legal-hold/release")
    @RequiresPermission(value = CorePermissions.DOCUMENT_RETENTION_MANAGE, tenantWide = true)
    public DueDocument release(@PathVariable UUID id, @RequestBody Reason body) {
        return retention.releaseHold(id, body.reason());
    }
}
