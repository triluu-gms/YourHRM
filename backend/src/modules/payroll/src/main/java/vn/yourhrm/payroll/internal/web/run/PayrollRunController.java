package vn.yourhrm.payroll.internal.web.run;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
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
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.RunApprovalService;
import vn.yourhrm.payroll.internal.application.run.RunApprovalService.UnlockView;
import vn.yourhrm.payroll.internal.application.run.RunCalculator;
import vn.yourhrm.payroll.internal.application.run.RunService;
import vn.yourhrm.payroll.internal.application.run.RunService.ChangeView;
import vn.yourhrm.payroll.internal.application.run.RunService.CreateRequest;
import vn.yourhrm.payroll.internal.application.run.RunService.EmployeeDetail;
import vn.yourhrm.payroll.internal.application.run.RunService.EmployeeView;
import vn.yourhrm.payroll.internal.application.run.RunService.ExceptionReport;
import vn.yourhrm.payroll.internal.application.run.RunService.PopulationRequest;
import vn.yourhrm.payroll.internal.application.run.RunService.PopulationView;
import vn.yourhrm.payroll.internal.application.run.RunService.Reproduction;
import vn.yourhrm.payroll.internal.application.run.RunService.RunView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Payroll runs (EP-PAY-04, US-PAY-027..041). Approval itself is a task of Core's workflow ({@code pay.RUN_APPROVAL}). */
@Entitled(value = "module.pay", legalEntityOf = "pay.run")
@RestController
@RequestMapping("/api/v1/payroll/runs")
class PayrollRunController {

    /** @param reason cancellation / unlock reason; {@code note} for a hold release */
    record ReasonRequest(String reason) {
    }

    record PaidRequest(LocalDate paidOn) {
    }

    private final RunService runs;
    private final RunCalculator calculator;
    private final RunApprovalService approvals;
    private final EntitlementCheck entitlement;

    PayrollRunController(RunService runs, RunCalculator calculator, RunApprovalService approvals,
            EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.runs = runs;
        this.calculator = calculator;
        this.approvals = approvals;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.RUN_UPDATE)
    public RunView create(@RequestBody CreateRequest request) {
        entitlement.requireChange("module.pay", "pay.pay-group", request.payGroupId());
        return runs.create(request);
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public List<RunView> list(@RequestParam(required = false) UUID payGroupId,
            @RequestParam(required = false) UUID payPeriodId, @RequestParam(required = false) String status,
            @RequestParam(required = false) String runType) {
        return runs.list(payGroupId, payPeriodId, status, runType);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public RunView get(@PathVariable UUID id) {
        return runs.get(id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(PayrollPermissions.RUN_UPDATE)
    public void delete(@PathVariable UUID id) {
        runs.delete(id);
    }

    @PostMapping("/{id}/calculate")
    @RequiresPermission(PayrollPermissions.RUN_UPDATE)
    public RunView calculate(@PathVariable UUID id) {
        calculator.calculate(id);
        return runs.get(id);
    }

    @PostMapping("/{id}/cancel")
    @RequiresPermission(PayrollPermissions.RUN_UPDATE)
    public RunView cancel(@PathVariable UUID id, @RequestBody ReasonRequest request) {
        return runs.cancel(id, request == null ? null : request.reason());
    }

    /** US-PAY-084: the chosen employees (filter or imported employee numbers) and the enabled components. */
    record PopulationBody(List<UUID> employmentIds, List<String> employeeNos, List<UUID> orgUnitIds,
            List<String> workerCategoryCodes, List<String> employeeCategoryCodes, List<String> components) {
    }

    @PutMapping("/{id}/population")
    @RequiresPermission(PayrollPermissions.RUN_UPDATE)
    public PopulationView population(@PathVariable UUID id, @RequestBody PopulationBody body) {
        PopulationBody b = body == null ? new PopulationBody(null, null, null, null, null, null) : body;
        return runs.population(id, new PopulationRequest(b.employmentIds(), b.employeeNos(), b.orgUnitIds(),
                b.workerCategoryCodes(), b.employeeCategoryCodes()), b.components());
    }

    @PostMapping("/{id}/defer-input-changes")
    @RequiresPermission(PayrollPermissions.RUN_UPDATE)
    public RunView deferInputChanges(@PathVariable UUID id) {
        return runs.deferInputChanges(id);
    }

    @GetMapping("/{id}/employees")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public List<EmployeeView> employees(@PathVariable UUID id, @RequestParam(required = false) String status) {
        return runs.employees(id, status);
    }

    @GetMapping("/{id}/employees/{employmentId}")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public EmployeeDetail employee(@PathVariable UUID id, @PathVariable UUID employmentId) {
        return runs.employee(id, employmentId);
    }

    @GetMapping("/{id}/exceptions")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public ExceptionReport exceptions(@PathVariable UUID id) {
        return runs.exceptions(id);
    }

    @GetMapping("/{id}/changes")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public List<ChangeView> changes(@PathVariable UUID id) {
        return runs.changes(id);
    }

    @PostMapping("/{id}/reproduce")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public Reproduction reproduce(@PathVariable UUID id) {
        return runs.reproduce(id);
    }

    @PostMapping("/{id}/submit")
    @RequiresPermission(PayrollPermissions.RUN_SUBMIT)
    public RunView submit(@PathVariable UUID id) {
        return approvals.submit(id);
    }

    @PostMapping("/{id}/withdraw")
    @RequiresPermission(PayrollPermissions.RUN_SUBMIT)
    public RunView withdraw(@PathVariable UUID id) {
        return approvals.withdraw(id);
    }

    @PostMapping("/{id}/release-hold")
    @RequiresPermission(PayrollPermissions.RUN_SUBMIT)
    public RunView releaseHold(@PathVariable UUID id, @RequestBody(required = false) ReasonRequest request) {
        return approvals.releaseForReopen(id, request == null ? null : request.reason());
    }

    @PostMapping("/{id}/unlock-requests")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.RUN_UNLOCK)
    public UnlockView requestUnlock(@PathVariable UUID id, @RequestBody ReasonRequest request) {
        return approvals.requestUnlock(id, request == null ? null : request.reason());
    }

    @GetMapping("/{id}/unlock-requests")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public List<UnlockView> unlockRequests(@PathVariable UUID id) {
        return approvals.unlockRequests(id);
    }

    @PostMapping("/{id}/paid")
    @RequiresPermission(PayrollPermissions.RUN_PAY)
    public RunView paid(@PathVariable UUID id, @RequestBody(required = false) PaidRequest request) {
        return runs.markPaid(id, request == null ? null : request.paidOn());
    }

    @PostMapping("/{id}/close")
    @RequiresPermission(PayrollPermissions.RUN_PAY)
    public RunView close(@PathVariable UUID id) {
        return runs.close(id);
    }
}
