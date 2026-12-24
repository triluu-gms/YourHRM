package vn.yourhrm.payroll.internal.web.priorincome;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.priorincome.PriorIncomeService;
import vn.yourhrm.payroll.internal.application.priorincome.PriorIncomeService.IncomeView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Prior-employer income in the tax year for the PIT finalisation (BR-PAY-063). Amounts in VND. */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/pit/prior-income")
class PriorIncomeController {

    private final PriorIncomeService service;

    PriorIncomeController(PriorIncomeService service) {
        this.service = service;
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public List<IncomeView> list(@RequestParam UUID legalEntityId, @RequestParam(required = false) Integer taxYear,
            @RequestParam(required = false) UUID employmentId) {
        return service.list(legalEntityId, taxYear, employmentId);
    }

    @PostMapping("/pull")
    @RequiresPermission(PayrollPermissions.PIT_PRIOR_INCOME)
    public IncomeView pull(@RequestBody PriorIncomeService.PullRequest req) {
        return service.pull(req);
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.PIT_PRIOR_INCOME)
    public IncomeView create(@RequestBody PriorIncomeService.CreateRequest req) {
        return service.create(req);
    }

    @PostMapping("/{id}/cancel")
    @RequiresPermission(PayrollPermissions.PIT_PRIOR_INCOME)
    public IncomeView cancel(@PathVariable UUID id, @RequestBody PriorIncomeService.CancelRequest req) {
        return service.cancel(id, req);
    }
}
