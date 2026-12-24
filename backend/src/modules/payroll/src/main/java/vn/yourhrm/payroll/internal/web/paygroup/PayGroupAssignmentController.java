package vn.yourhrm.payroll.internal.web.paygroup;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupAssignmentService;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupAssignmentService.AssignmentView;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupAssignmentService.BatchResult;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupAssignmentService.RuleInput;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupAssignmentService.RuleView;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupAssignmentService.UnassignedView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Pay-group assignment rules and the employment → pay group assignment (BR-PAY-085, US-PAY-021, IF-PAY-P-19). Dates
 * are ISO {@code yyyy-MM-dd}; {@code validTo} is exclusive. Every change emits {@code pay.PayGroupAssigned}.
 */
@Entitled("module.pay")
@RestController
class PayGroupAssignmentController {

    private final PayGroupAssignmentService service;
    private final EntitlementCheck entitlement;

    PayGroupAssignmentController(PayGroupAssignmentService service, EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.service = service;
    }

    record RuleRequest(UUID payGroupId, @Size(max = 40) String workerCategoryCode,
            @Size(max = 40) String employeeCategoryCode, UUID locationId, Integer priority, LocalDate validFrom,
            LocalDate validTo, String status, Integer version) {

        RuleInput toInput() {
            return new RuleInput(payGroupId, workerCategoryCode, employeeCategoryCode, locationId, priority,
                    validFrom, validTo, status);
        }
    }

    record AssignRequest(@NotNull UUID employmentId, @NotNull UUID payGroupId, @NotNull LocalDate validFrom,
            LocalDate validTo, @Size(max = 40) String reasonCode) {
    }

    record ApplyRulesRequest(@NotNull UUID legalEntityId, LocalDate asOf) {
    }

    // ------------------------------------------------------------------------------------------- rules

    @GetMapping("/api/v1/payroll/pay-group-rules")
    @RequiresPermission(PayrollPermissions.PAYGROUP_VIEW)
    public List<RuleView> rules(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) UUID payGroupId) {
        return service.rules(legalEntityId, payGroupId);
    }

    @PostMapping("/api/v1/payroll/pay-group-rules")
    @RequiresPermission(PayrollPermissions.PAYGROUP_UPDATE)
    public ResponseEntity<RuleView> createRule(@Valid @RequestBody RuleRequest req) {
        entitlement.requireChange("module.pay", "pay.pay-group", req.payGroupId());
        RuleView v = service.createRule(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/pay-group-rules/" + v.id())).body(v);
    }

    @PutMapping("/api/v1/payroll/pay-group-rules/{id}")
    @RequiresPermission(PayrollPermissions.PAYGROUP_UPDATE)
    public RuleView updateRule(@PathVariable UUID id, @Valid @RequestBody RuleRequest req) {
        entitlement.requireChange("module.pay", "pay.pay-group", req.payGroupId());
        return service.updateRule(id, req.toInput(), req.version());
    }

    // ------------------------------------------------------------------------------------------- assignments

    @GetMapping("/api/v1/payroll/pay-group-assignments")
    @RequiresPermission(PayrollPermissions.PAYGROUP_VIEW)
    public List<AssignmentView> assignments(@RequestParam UUID employmentId,
            @RequestParam(defaultValue = "false") boolean withCancelled) {
        return service.assignments(employmentId, withCancelled);
    }

    /** BR-PAY-085 exception list: employed on {@code asOf} (default today) without a pay group. */
    @GetMapping("/api/v1/payroll/pay-group-assignments/unassigned")
    @RequiresPermission(PayrollPermissions.PAYGROUP_VIEW)
    public List<UnassignedView> unassigned(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) LocalDate asOf) {
        return service.unassigned(legalEntityId, asOf);
    }

    /** A manual override with a reason; returns every row the change touched. */
    @PostMapping("/api/v1/payroll/pay-group-assignments")
    @RequiresPermission(PayrollPermissions.PAYGROUP_ASSIGN)
    public List<AssignmentView> assign(@Valid @RequestBody AssignRequest req) {
        entitlement.requireChange("module.pay", "pay.pay-group", req.payGroupId());
        return service.assign(req.employmentId(), req.payGroupId(), req.validFrom(), req.validTo(),
                req.reasonCode());
    }

    /** Cancels a manual override; the rules assign its range again. */
    @PostMapping("/api/v1/payroll/pay-group-assignments/{id}/cancel")
    @RequiresPermission(PayrollPermissions.PAYGROUP_ASSIGN)
    public List<AssignmentView> cancel(@PathVariable UUID id) {
        return service.cancelOverride(id);
    }

    /** Assigns by rule the employments of the legal entity employed on {@code asOf} without a pay group. */
    @PostMapping("/api/v1/payroll/pay-group-assignments/apply-rules")
    @RequiresPermission(PayrollPermissions.PAYGROUP_ASSIGN)
    public BatchResult applyRules(@Valid @RequestBody ApplyRulesRequest req) {
        entitlement.requireChange("module.pay", req.legalEntityId());
        return service.applyRules(req.legalEntityId(), req.asOf());
    }
}
