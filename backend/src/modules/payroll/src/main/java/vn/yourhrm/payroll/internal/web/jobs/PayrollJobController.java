package vn.yourhrm.payroll.internal.web.jobs;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.jobs.PayrollNightlyJob;
import vn.yourhrm.payroll.internal.application.jobs.PayrollNightlyJob.NightlyReport;
import vn.yourhrm.payroll.internal.infra.jobs.PayJobStore.Report;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The payroll jobs: the reports of the nightly job (BR-PAY-084, BR-PAY-123; P21-01/P21-02) and of the scheduled payslip
 * publication and residency check ({@code ?job=PAYSLIP_PUBLISH|RESIDENCY_CHECK}), and a manual nightly run.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/jobs")
class PayrollJobController {

    private final PayrollNightlyJob jobs;
    private final BusinessClock clock;

    PayrollJobController(PayrollNightlyJob jobs, BusinessClock clock) {
        this.jobs = jobs;
        this.clock = clock;
    }

    @GetMapping("/reports")
    @RequiresPermission(PayrollPermissions.JOB_VIEW)
    public List<Report> reports(@RequestParam(required = false) String job,
            @RequestParam(required = false) Integer limit) {
        return jobs.reports(job, limit);
    }

    @GetMapping("/reports/{id}")
    @RequiresPermission(PayrollPermissions.JOB_VIEW)
    public Report report(@PathVariable UUID id) {
        return jobs.report(id);
    }

    @PostMapping("/nightly/run")
    @RequiresPermission(PayrollPermissions.JOB_RUN)
    public NightlyReport run() {
        return jobs.runInScope(clock.today());
    }
}
