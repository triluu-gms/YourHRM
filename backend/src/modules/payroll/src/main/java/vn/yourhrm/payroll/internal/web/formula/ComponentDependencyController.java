package vn.yourhrm.payroll.internal.web.formula;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.formula.FormulaAuthoringService;
import vn.yourhrm.payroll.internal.application.formula.FormulaAuthoringService.Dependencies;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The dependency list of a pay component on a date (US-PAY-007, BR-PAY-005): the formula it uses and everything that
 * formula references, the components it depends on and the components that depend on it, directly and transitively.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/components")
class ComponentDependencyController {

    private final FormulaAuthoringService authoring;

    ComponentDependencyController(FormulaAuthoringService authoring) {
        this.authoring = authoring;
    }

    @GetMapping("/{id}/dependencies")
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public Dependencies dependencies(@PathVariable UUID id,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return authoring.dependencies(id, asOf);
    }
}
