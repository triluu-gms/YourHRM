package vn.yourhrm.payroll.internal.web.run;

import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.RunAuditService;
import vn.yourhrm.payroll.internal.application.run.RunAuditService.RunAuditView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** The audited objects of a payroll run, for the per-run audit screen (US-PAY-111). */
@Entitled(value = "module.pay", legalEntityOf = "pay.run", recordParam = "runId")
@RestController
@RequestMapping("/api/v1/payroll/runs/{runId}/audit-objects")
class RunAuditController {

    private final RunAuditService service;

    RunAuditController(RunAuditService service) {
        this.service = service;
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public RunAuditView objects(@PathVariable UUID runId) {
        return service.objects(runId);
    }
}
