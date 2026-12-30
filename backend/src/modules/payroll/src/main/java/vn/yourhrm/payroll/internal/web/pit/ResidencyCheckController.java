package vn.yourhrm.payroll.internal.web.pit;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.ResidencyCheckService;
import vn.yourhrm.payroll.internal.application.pit.ResidencyCheckService.CheckView;
import vn.yourhrm.payroll.internal.application.pit.ResidencyCheckService.RunResult;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** The 183-day residency check of a legal entity (US-PAY-077): run, list, send to People or dismiss. */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/pit/residency-checks")
class ResidencyCheckController {

    private final ResidencyCheckService checks;

    ResidencyCheckController(ResidencyCheckService checks) {
        this.checks = checks;
    }

    @PostMapping("/run")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public RunResult run(@RequestParam UUID legalEntityId, @RequestParam(required = false) Integer taxYear,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return checks.run(legalEntityId, taxYear, asOf);
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public List<CheckView> list(@RequestParam UUID legalEntityId, @RequestParam int taxYear) {
        return checks.list(legalEntityId, taxYear);
    }

    @PostMapping("/{id}/send")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public CheckView send(@PathVariable UUID id) {
        return checks.send(id);
    }

    @PostMapping("/{id}/dismiss")
    @RequiresPermission(PayrollPermissions.PIT_UPDATE)
    public CheckView dismiss(@PathVariable UUID id) {
        return checks.dismiss(id);
    }
}
