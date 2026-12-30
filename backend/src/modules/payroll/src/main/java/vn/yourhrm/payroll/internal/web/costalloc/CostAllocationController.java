package vn.yourhrm.payroll.internal.web.costalloc;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.costalloc.CostAllocationService;
import vn.yourhrm.payroll.internal.application.costalloc.CostAllocationService.HoursInput;
import vn.yourhrm.payroll.internal.application.costalloc.CostAllocationService.HoursView;
import vn.yourhrm.payroll.internal.application.costalloc.CostAllocationService.RuleInput;
import vn.yourhrm.payroll.internal.application.costalloc.CostAllocationService.RuleView;
import vn.yourhrm.payroll.internal.application.costalloc.CostAllocationService.RunAllocationView;
import vn.yourhrm.payroll.internal.application.costalloc.CostAllocationService.SplitInput;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Cost allocation (BR-PAY-114): rules (PERCENT / PROJECT_TIME), project hours per month, and the allocation of an
 * approved run's employee cost to cost centres / projects for the GL journal. Amounts in VND; {@code validTo}
 * exclusive.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll")
class CostAllocationController {

    private final CostAllocationService service;

    CostAllocationController(CostAllocationService service) {
        this.service = service;
    }

    record RuleRequest(UUID legalEntityId, UUID orgUnitId, UUID employmentId, String basis, List<SplitInput> splits,
            LocalDate validFrom, LocalDate validTo, String note, Integer version) {

        RuleInput toInput() {
            return new RuleInput(legalEntityId, orgUnitId, employmentId, basis, splits, validFrom, validTo, note);
        }
    }

    record HoursRequest(LocalDate periodMonth, List<HoursInput> rows) {
    }

    @GetMapping("/cost-allocation-rules")
    @RequiresPermission(PayrollPermissions.COSTALLOC_VIEW)
    public List<RuleView> rules(@RequestParam(required = false) UUID legalEntityId) {
        return service.rules(legalEntityId);
    }

    @PostMapping("/cost-allocation-rules")
    @RequiresPermission(PayrollPermissions.COSTALLOC_UPDATE)
    public ResponseEntity<RuleView> create(@RequestBody RuleRequest req) {
        RuleView v = service.create(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/cost-allocation-rules/" + v.id())).body(v);
    }

    @PutMapping("/cost-allocation-rules/{id}")
    @RequiresPermission(PayrollPermissions.COSTALLOC_UPDATE)
    public RuleView update(@PathVariable UUID id, @RequestBody RuleRequest req) {
        return service.update(id, req.toInput(), req.version());
    }

    @DeleteMapping("/cost-allocation-rules/{id}")
    @RequiresPermission(PayrollPermissions.COSTALLOC_UPDATE)
    public ResponseEntity<Void> delete(@PathVariable UUID id, @RequestParam Integer version) {
        service.delete(id, version);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/cost-allocation-hours")
    @RequiresPermission(PayrollPermissions.COSTALLOC_VIEW)
    public List<HoursView> hours(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate periodMonth,
            @RequestParam(required = false) UUID employmentId) {
        return service.hours(periodMonth, employmentId);
    }

    @PutMapping("/cost-allocation-hours")
    @RequiresPermission(PayrollPermissions.COSTALLOC_UPDATE)
    public List<HoursView> saveHours(@RequestBody HoursRequest req) {
        return service.saveHours(req.periodMonth(), req.rows());
    }

    @DeleteMapping("/cost-allocation-hours/{id}")
    @RequiresPermission(PayrollPermissions.COSTALLOC_UPDATE)
    public ResponseEntity<Void> deleteHours(@PathVariable UUID id) {
        service.deleteHours(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/runs/{runId}/cost-allocation")
    @RequiresPermission(PayrollPermissions.COSTALLOC_VIEW)
    public RunAllocationView allocation(@PathVariable UUID runId) {
        return service.allocation(runId);
    }

    @PostMapping("/runs/{runId}/cost-allocation")
    @RequiresPermission(PayrollPermissions.COSTALLOC_UPDATE)
    public RunAllocationView allocate(@PathVariable UUID runId) {
        return service.allocate(runId);
    }
}
