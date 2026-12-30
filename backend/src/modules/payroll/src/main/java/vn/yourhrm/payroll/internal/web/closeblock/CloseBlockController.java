package vn.yourhrm.payroll.internal.web.closeblock;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.closeblock.CloseBlockService;
import vn.yourhrm.payroll.internal.application.closeblock.CloseBlockService.CatalogueEntry;
import vn.yourhrm.payroll.internal.application.closeblock.CloseBlockService.CheckView;
import vn.yourhrm.payroll.internal.application.closeblock.CloseBlockService.RuleRequest;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks.Outcome;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks.Rule;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** The configurable blockers of the payroll close (BR-PAY-080) and the close check of a run. */
@Entitled(value = "module.pay", legalEntityOf = "pay.run", recordParam = "runId")
@RestController
@RequestMapping("/api/v1/payroll/close-rules")
class CloseBlockController {

    private final CloseBlockService service;

    CloseBlockController(CloseBlockService service) {
        this.service = service;
    }

    @GetMapping("/catalogue")
    @RequiresPermission(PayrollPermissions.CLOSE_RULE_VIEW)
    public List<CatalogueEntry> catalogue() {
        return service.catalogue();
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.CLOSE_RULE_VIEW)
    public List<Rule> rules() {
        return service.rules();
    }

    @PutMapping
    @RequiresPermission(PayrollPermissions.CLOSE_RULE_UPDATE)
    public Rule save(@RequestBody RuleRequest request) {
        return service.save(request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(PayrollPermissions.CLOSE_RULE_UPDATE)
    public void delete(@PathVariable UUID id) {
        service.delete(id);
    }

    /** What closing the run would find now. */
    @GetMapping("/runs/{runId}/preview")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public Outcome preview(@PathVariable UUID runId) {
        return service.preview(runId);
    }

    /** The close attempts of the run, newest first. */
    @GetMapping("/runs/{runId}/checks")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public List<CheckView> checks(@PathVariable UUID runId) {
        return service.checks(runId);
    }
}
