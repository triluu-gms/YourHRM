package vn.yourhrm.attendance.internal.web.policy;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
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
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.policy.PolicyService;
import vn.yourhrm.attendance.internal.application.policy.PolicyService.AssignmentInput;
import vn.yourhrm.attendance.internal.application.policy.PolicyService.EffectiveView;
import vn.yourhrm.attendance.internal.application.policy.PolicyService.SetInput;
import vn.yourhrm.attendance.internal.infra.policy.PolicyStore.AssignmentRow;
import vn.yourhrm.attendance.internal.infra.policy.PolicyStore.SetRow;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * T&amp;A policy sets and their effective-dated assignment (BR-ATT-083): tolerance (BR-ATT-034), overtime detection
 * (BR-ATT-043) and TOIL (BR-ATT-050).
 */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance")
class PolicyController {

    private final PolicyService policies;

    PolicyController(PolicyService policies) {
        this.policies = policies;
    }

    record SetBody(String policyKind, String code, String nameVi, String nameEn, Map<String, Object> rules,
            String status, Integer version) {
    }

    record AssignmentBody(String policyKind, UUID policySetId, String targetType, UUID legalEntityId,
            UUID orgUnitId, String employeeGroup, UUID employmentId, LocalDate validFrom, LocalDate validTo,
            String note) {
    }

    record EndBody(LocalDate validTo, Integer version) {
    }

    @GetMapping("/policy-sets")
    @RequiresPermission(AttendancePermissions.POLICY_VIEW)
    public List<SetRow> sets(@RequestParam(required = false) String kind) {
        return policies.sets(kind);
    }

    @GetMapping("/policy-sets/{id}")
    @RequiresPermission(AttendancePermissions.POLICY_VIEW)
    public SetRow set(@PathVariable UUID id) {
        return policies.set(id);
    }

    @PostMapping("/policy-sets")
    @RequiresPermission(AttendancePermissions.POLICY_UPDATE)
    public ResponseEntity<SetRow> create(@RequestBody SetBody b) {
        return ResponseEntity.status(201).body(policies.createSet(new SetInput(b.policyKind(), b.code(), b.nameVi(),
                b.nameEn(), b.rules(), b.status(), b.version())));
    }

    @PutMapping("/policy-sets/{id}")
    @RequiresPermission(AttendancePermissions.POLICY_UPDATE)
    public SetRow update(@PathVariable UUID id, @RequestBody SetBody b) {
        return policies.updateSet(id, new SetInput(b.policyKind(), b.code(), b.nameVi(), b.nameEn(), b.rules(),
                b.status(), b.version()));
    }

    @GetMapping("/policy-assignments")
    @RequiresPermission(AttendancePermissions.POLICY_VIEW)
    public List<AssignmentRow> assignments(@RequestParam(required = false) String kind,
            @RequestParam(required = false) UUID policySetId) {
        return policies.assignments(kind, policySetId);
    }

    @PostMapping("/policy-assignments")
    @RequiresPermission(AttendancePermissions.POLICY_UPDATE)
    public ResponseEntity<AssignmentRow> assign(@RequestBody AssignmentBody b) {
        return ResponseEntity.status(201).body(policies.assign(new AssignmentInput(b.policyKind(), b.policySetId(),
                b.targetType(), b.legalEntityId(), b.orgUnitId(), b.employeeGroup(), b.employmentId(), b.validFrom(),
                b.validTo(), b.note())));
    }

    @PostMapping("/policy-assignments/{id}/end")
    @RequiresPermission(AttendancePermissions.POLICY_UPDATE)
    public AssignmentRow end(@PathVariable UUID id, @RequestBody EndBody b) {
        return policies.end(id, b.validTo(), b.version());
    }

    @DeleteMapping("/policy-assignments/{id}")
    @RequiresPermission(AttendancePermissions.POLICY_UPDATE)
    public ResponseEntity<Void> remove(@PathVariable UUID id, @RequestParam(required = false) Integer version) {
        policies.remove(id, version, LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")));
        return ResponseEntity.noContent().build();
    }

    /** Which policy set of each kind applies to the employment on the date (null = phase-1 defaults). */
    @GetMapping("/employments/{employmentId}/policies")
    @RequiresPermission(AttendancePermissions.POLICY_VIEW)
    public EffectiveView effective(@PathVariable UUID employmentId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return policies.effective(employmentId, date);
    }
}
