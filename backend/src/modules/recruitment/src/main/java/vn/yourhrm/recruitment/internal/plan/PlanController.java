package vn.yourhrm.recruitment.internal.plan;

import java.util.List;
import java.util.UUID;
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
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.plan.PlanService.CreatePlan;
import vn.yourhrm.recruitment.internal.plan.PlanService.LineInput;
import vn.yourhrm.recruitment.internal.plan.PlanService.LineView;
import vn.yourhrm.recruitment.internal.plan.PlanService.PlanView;
import vn.yourhrm.recruitment.internal.plan.PlanService.PrefillResult;
import vn.yourhrm.recruitment.internal.plan.PlanService.UpdatePlan;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Staffing plans (BR-REC-001..006): versions, lines, pre-fill, submit, revise, plan vs actual. */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/staffing-plans")
class PlanController {

    private final PlanService plans;
    private final PlanActualService actual;

    PlanController(PlanService plans, PlanActualService actual) {
        this.plans = plans;
        this.actual = actual;
    }

    record ReviseRequest(String changeReason) {
    }

    @GetMapping
    @RequiresPermission(RecruitmentPermissions.PLAN_VIEW)
    public List<PlanView> list(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) String status) {
        return plans.list(legalEntityId, status);
    }

    @PostMapping
    @RequiresPermission(RecruitmentPermissions.PLAN_UPDATE)
    public ResponseEntity<PlanView> create(@RequestBody CreatePlan r) {
        return ResponseEntity.status(201).body(plans.create(r));
    }

    @GetMapping("/{id}")
    @RequiresPermission(RecruitmentPermissions.PLAN_VIEW)
    public PlanView get(@PathVariable UUID id) {
        return plans.get(id);
    }

    @GetMapping("/{id}/versions")
    @RequiresPermission(RecruitmentPermissions.PLAN_VIEW)
    public List<PlanView> versions(@PathVariable UUID id) {
        return plans.versions(id);
    }

    @PutMapping("/{id}")
    @RequiresPermission(RecruitmentPermissions.PLAN_UPDATE)
    public PlanView update(@PathVariable UUID id, @RequestBody UpdatePlan r) {
        return plans.update(id, r);
    }

    @DeleteMapping("/{id}")
    @RequiresPermission(RecruitmentPermissions.PLAN_UPDATE)
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        plans.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/revise")
    @RequiresPermission(RecruitmentPermissions.PLAN_UPDATE)
    public ResponseEntity<PlanView> revise(@PathVariable UUID id, @RequestBody ReviseRequest r) {
        return ResponseEntity.status(201).body(plans.revise(id, r.changeReason()));
    }

    @PostMapping("/{id}/prefill")
    @RequiresPermission(RecruitmentPermissions.PLAN_UPDATE)
    public PrefillResult prefill(@PathVariable UUID id) {
        return plans.prefill(id);
    }

    @PostMapping("/{id}/lines")
    @RequiresPermission(RecruitmentPermissions.PLAN_UPDATE)
    public ResponseEntity<LineView> addLine(@PathVariable UUID id, @RequestBody LineInput r) {
        return ResponseEntity.status(201).body(plans.addLine(id, r));
    }

    @PutMapping("/{id}/lines/{lineId}")
    @RequiresPermission(RecruitmentPermissions.PLAN_UPDATE)
    public LineView updateLine(@PathVariable UUID id, @PathVariable UUID lineId, @RequestBody LineInput r) {
        return plans.updateLine(id, lineId, r);
    }

    @PostMapping("/{id}/lines/{lineId}/confirm-remap")
    @RequiresPermission(RecruitmentPermissions.PLAN_UPDATE)
    public LineView confirmRemap(@PathVariable UUID id, @PathVariable UUID lineId) {
        return plans.confirmRemap(id, lineId);
    }

    @DeleteMapping("/{id}/lines/{lineId}")
    @RequiresPermission(RecruitmentPermissions.PLAN_UPDATE)
    public ResponseEntity<Void> deleteLine(@PathVariable UUID id, @PathVariable UUID lineId) {
        plans.deleteLine(id, lineId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/submit")
    @RequiresPermission(RecruitmentPermissions.PLAN_UPDATE)
    public PlanView submit(@PathVariable UUID id) {
        return plans.submit(id);
    }

    /** BR-REC-005 / R-01: budget vs actual, open vacancies, accepted-not-started and variance per line. */
    @GetMapping("/{id}/actuals")
    @RequiresPermission(RecruitmentPermissions.PLAN_VIEW)
    public PlanActualService.PlanActual actuals(@PathVariable UUID id) {
        return actual.planActual(id);
    }
}
