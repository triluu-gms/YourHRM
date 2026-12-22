package vn.yourhrm.recruitment.internal.requisition;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.OpenVacancies;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.requisition.RequisitionService.PlanCheckView;
import vn.yourhrm.recruitment.internal.requisition.RequisitionService.RequisitionInput;
import vn.yourhrm.recruitment.internal.requisition.RequisitionService.RequisitionView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Job requisitions (BR-REC-007..011, 019): raise, plan check, submit, hold / resume / close / cancel. */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/requisitions")
class RequisitionController {

    private final RequisitionService requisitions;
    private final OpenVacancies vacancies;

    RequisitionController(RequisitionService requisitions, OpenVacancies vacancies) {
        this.requisitions = requisitions;
        this.vacancies = vacancies;
    }

    record ReasonRequest(String reason, String reasonCode) {
    }

    @GetMapping
    @RequiresPermission(RecruitmentPermissions.REQUISITION_VIEW)
    public List<RequisitionView> list(@RequestParam(required = false) String status,
            @RequestParam(required = false) UUID orgUnitId, @RequestParam(required = false) UUID legalEntityId,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") int offset) {
        return requisitions.list(status, orgUnitId, legalEntityId, limit, offset);
    }

    @PostMapping
    @RequiresPermission(RecruitmentPermissions.REQUISITION_CREATE)
    public ResponseEntity<RequisitionView> create(@RequestBody RequisitionInput r) {
        return ResponseEntity.status(201).body(requisitions.create(r));
    }

    /** BR-REC-008 before saving: how the values would be classified against the approved plan. */
    @GetMapping("/plan-check")
    @RequiresPermission(RecruitmentPermissions.REQUISITION_CREATE)
    public PlanCheckView planCheck(@RequestParam UUID legalEntityId, @RequestParam UUID orgUnitId,
            @RequestParam(required = false) UUID positionId, @RequestParam(defaultValue = "1") int vacancies,
            @RequestParam(required = false) LocalDate targetStartDate) {
        return requisitions.planCheck(legalEntityId, orgUnitId, positionId, vacancies, targetStartDate);
    }

    /** P6: open and accepted-not-started vacancies per org unit × position. */
    @GetMapping("/open-vacancies")
    @RequiresPermission(RecruitmentPermissions.PLANNING_REPORT_VIEW)
    public List<OpenVacancies.Vacancy> openVacancies(@RequestParam(required = false) UUID legalEntityId) {
        return vacancies.byOrgUnitAndPosition(legalEntityId);
    }

    @GetMapping("/{id}")
    @RequiresPermission(RecruitmentPermissions.REQUISITION_VIEW)
    public RequisitionView get(@PathVariable UUID id) {
        return requisitions.get(id);
    }

    @GetMapping("/{id}/plan-check")
    @RequiresPermission(RecruitmentPermissions.REQUISITION_VIEW)
    public PlanCheckView planCheckOf(@PathVariable UUID id) {
        return requisitions.planCheck(id);
    }

    @PutMapping("/{id}")
    @RequiresPermission(RecruitmentPermissions.REQUISITION_CREATE)
    public RequisitionView update(@PathVariable UUID id, @RequestBody RequisitionInput r) {
        return requisitions.update(id, r);
    }

    @PostMapping("/{id}/submit")
    @RequiresPermission(RecruitmentPermissions.REQUISITION_CREATE)
    public RequisitionView submit(@PathVariable UUID id) {
        return requisitions.submit(id);
    }

    @PostMapping("/{id}/hold")
    @RequiresPermission(RecruitmentPermissions.REQUISITION_UPDATE)
    public RequisitionView hold(@PathVariable UUID id, @RequestBody(required = false) ReasonRequest r) {
        return requisitions.hold(id, r == null ? null : r.reason());
    }

    @PostMapping("/{id}/resume")
    @RequiresPermission(RecruitmentPermissions.REQUISITION_UPDATE)
    public RequisitionView resume(@PathVariable UUID id) {
        return requisitions.resume(id);
    }

    @PostMapping("/{id}/close")
    @RequiresPermission(RecruitmentPermissions.REQUISITION_UPDATE)
    public RequisitionView close(@PathVariable UUID id, @RequestBody ReasonRequest r) {
        return requisitions.close(id, false, r.reasonCode());
    }

    @PostMapping("/{id}/cancel")
    @RequiresPermission(RecruitmentPermissions.REQUISITION_UPDATE)
    public RequisitionView cancel(@PathVariable UUID id, @RequestBody ReasonRequest r) {
        return requisitions.close(id, true, r.reasonCode());
    }
}
