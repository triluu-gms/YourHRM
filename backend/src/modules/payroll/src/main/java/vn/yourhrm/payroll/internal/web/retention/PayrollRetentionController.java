package vn.yourhrm.payroll.internal.web.retention;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.PayrollRetentionPolicies.Policy;
import vn.yourhrm.payroll.internal.application.retention.PayrollRetentionService;
import vn.yourhrm.payroll.internal.application.retention.PayrollRetentionService.ArchiveResult;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Retention classes of payroll records and the archiving of old result lines (US-PAY-113, BR-PAY-123). */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/retention")
class PayrollRetentionController {

    record ArchiveRequest(LocalDate beforeMonth) {
    }

    private final PayrollRetentionService service;

    PayrollRetentionController(PayrollRetentionService service) {
        this.service = service;
    }

    @GetMapping("/policies")
    @RequiresPermission(PayrollPermissions.RETENTION_VIEW)
    public List<Policy> policies(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) LocalDate asOf) {
        return service.view(legalEntityId, asOf);
    }

    @PostMapping("/archive")
    @RequiresPermission(PayrollPermissions.RETENTION_ARCHIVE)
    public ArchiveResult archive(@RequestBody(required = false) ArchiveRequest request) {
        return service.archive(request == null ? null : request.beforeMonth());
    }
}
