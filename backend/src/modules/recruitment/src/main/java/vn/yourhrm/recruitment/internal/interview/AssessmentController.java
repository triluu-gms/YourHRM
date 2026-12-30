package vn.yourhrm.recruitment.internal.interview;

import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.interview.AssessmentService.AssessmentView;
import vn.yourhrm.recruitment.internal.interview.AssessmentService.AssignCommand;
import vn.yourhrm.recruitment.internal.interview.AssessmentService.ResultCommand;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Assessments of an application (BR-REC-038). */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment")
class AssessmentController {

    private final AssessmentService assessments;

    AssessmentController(AssessmentService assessments) {
        this.assessments = assessments;
    }

    @GetMapping("/applications/{applicationId}/assessments")
    @RequiresPermission(RecruitmentPermissions.ASSESSMENT_VIEW)
    public List<AssessmentView> list(@PathVariable UUID applicationId) {
        return assessments.forApplication(applicationId);
    }

    @PostMapping("/applications/{applicationId}/assessments")
    @RequiresPermission(RecruitmentPermissions.ASSESSMENT_MANAGE)
    public ResponseEntity<AssessmentView> assign(@PathVariable UUID applicationId, @RequestBody AssignCommand c) {
        return ResponseEntity.status(201).body(assessments.assign(applicationId, c));
    }

    @GetMapping("/assessments/{id}")
    @RequiresPermission(RecruitmentPermissions.ASSESSMENT_VIEW)
    public AssessmentView get(@PathVariable UUID id) {
        return assessments.view(id);
    }

    @PutMapping("/assessments/{id}/result")
    @RequiresPermission(RecruitmentPermissions.ASSESSMENT_MANAGE)
    public AssessmentView result(@PathVariable UUID id, @RequestBody ResultCommand c) {
        return assessments.recordResult(id, c);
    }

    @PostMapping("/assessments/{id}/cancel")
    @RequiresPermission(RecruitmentPermissions.ASSESSMENT_MANAGE)
    public AssessmentView cancel(@PathVariable UUID id) {
        return assessments.cancel(id);
    }
}
