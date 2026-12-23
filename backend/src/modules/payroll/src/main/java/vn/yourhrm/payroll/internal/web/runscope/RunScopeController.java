package vn.yourhrm.payroll.internal.web.runscope;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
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
import vn.yourhrm.payroll.internal.application.run.RunService.PopulationRequest;
import vn.yourhrm.payroll.internal.application.runscope.RunScopeService;
import vn.yourhrm.payroll.internal.application.runscope.RunScopeService.ScopeView;
import vn.yourhrm.payroll.internal.application.runscope.RunScopeService.ScopedCreateRequest;
import vn.yourhrm.payroll.internal.application.runscope.RunScopeService.ScopedRunView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Scoped runs (BR-PAY-073): a run for the whole pay group, a filtered subset or one employee, live or as a simulation.
 * The run is then calculated, reported and submitted through {@code /api/v1/payroll/runs/{id}/...}.
 */
@Entitled(value = "module.pay", legalEntityOf = "pay.run", recordParam = "runId")
@RestController
@RequestMapping("/api/v1/payroll/run-scopes")
class RunScopeController {

    /** The employees of the scope (the same criteria as an off-cycle run's population). */
    record PopulationBody(List<UUID> employmentIds, List<String> employeeNos, List<UUID> orgUnitIds,
            List<String> workerCategoryCodes, List<String> employeeCategoryCodes) {

        PopulationRequest request() {
            return new PopulationRequest(employmentIds, employeeNos, orgUnitIds, workerCategoryCodes,
                    employeeCategoryCodes);
        }
    }

    record CreateBody(UUID payGroupId, UUID payPeriodId, String runType, String subtypeCode, String pitMonthMode,
            PopulationBody population, List<String> components, String scopeKind, String mode, String note) {
    }

    record UpdateBody(PopulationBody population, String scopeKind) {
    }

    private final RunScopeService scopes;
    private final EntitlementCheck entitlement;

    RunScopeController(RunScopeService scopes, EntitlementCheck entitlement) {
        this.scopes = scopes;
        this.entitlement = entitlement;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.RUN_UPDATE)
    public ScopedRunView create(@RequestBody CreateBody b) {
        entitlement.requireChange("module.pay", "pay.pay-group", b.payGroupId());
        return scopes.create(new ScopedCreateRequest(b.payGroupId(), b.payPeriodId(), b.runType(), b.subtypeCode(),
                b.pitMonthMode(), b.population() == null ? null : b.population().request(), b.components(),
                b.scopeKind(), b.mode(), b.note()));
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public List<ScopeView> list(@RequestParam(required = false) UUID payGroupId,
            @RequestParam(required = false) UUID payPeriodId) {
        return scopes.list(payGroupId, payPeriodId);
    }

    @GetMapping("/{runId}")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public ScopeView get(@PathVariable UUID runId) {
        return scopes.get(runId);
    }

    @PutMapping("/{runId}")
    @RequiresPermission(PayrollPermissions.RUN_UPDATE)
    public ScopedRunView update(@PathVariable UUID runId, @RequestBody UpdateBody b) {
        return scopes.update(runId, b == null || b.population() == null ? null : b.population().request(),
                b == null ? null : b.scopeKind());
    }
}
