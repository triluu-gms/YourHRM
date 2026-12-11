package vn.yourhrm.payroll.internal.web.structure;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService.CriteriaView;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService.LineInput;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService.ResolutionView;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService.StructureInput;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService.StructureView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Salary structures (BRD 04 §4.1 BR-PAY-007, US-PAY-014): lines with default values or formula overrides, assignment
 * criteria with a priority, and the resolution for criteria or for one employee. Dates ISO; end dates exclusive.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/salary-structures")
class SalaryStructureController {

    private final SalaryStructureService service;

    SalaryStructureController(SalaryStructureService service) {
        this.service = service;
    }

    record StructureRequest(String code, String name, CriteriaView criteria, Integer priority, LocalDate validFrom,
            LocalDate validTo, Integer version) {

        StructureInput toInput() {
            return new StructureInput(code, name, criteria, priority, validFrom, validTo);
        }
    }

    record LinesRequest(List<LineInput> lines, Integer version) {
    }

    record StatusRequest(String status, Integer version) {
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public List<StructureView> list(@RequestParam(required = false) String status) {
        return service.list(status);
    }

    /** The structure that applies: to an employment, or to the given criteria. */
    @GetMapping("/resolve")
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public ResolutionView resolve(@RequestParam(required = false) UUID employmentId,
            @RequestParam(required = false) UUID legalEntityId, @RequestParam(required = false) UUID gradeId,
            @RequestParam(required = false) String employeeCategoryCode,
            @RequestParam(required = false) String workerCategoryCode,
            @RequestParam(required = false) String contractTypeCode, @RequestParam(required = false) UUID payGroupId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        if (employmentId != null) {
            return service.resolveForEmployment(employmentId, date);
        }
        return service.resolve(new CriteriaView(legalEntityId, gradeId, employeeCategoryCode, workerCategoryCode,
                contractTypeCode, payGroupId), date);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public StructureView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public ResponseEntity<StructureView> create(@RequestBody StructureRequest req) {
        StructureView v = service.create(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/salary-structures/" + v.id())).body(v);
    }

    @PutMapping("/{id}")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public StructureView update(@PathVariable UUID id, @RequestBody StructureRequest req) {
        return service.update(id, req.toInput(), req.version());
    }

    @PutMapping("/{id}/lines")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public StructureView lines(@PathVariable UUID id, @RequestBody LinesRequest req) {
        return service.replaceLines(id, req.lines(), req.version());
    }

    @PostMapping("/{id}/status")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public StructureView status(@PathVariable UUID id, @RequestBody StatusRequest req) {
        return service.setStatus(id, req.status(), req.version());
    }
}
