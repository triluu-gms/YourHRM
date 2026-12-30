package vn.yourhrm.people.internal.web.appraisal;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.appraisal.AppraisalAccess;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.AppraisalView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.GoalView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.ReviewView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.Actor;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.CheckinInput;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.Detail;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.GoalItem;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.ProbationApplied;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.ProbationResultInput;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.ProbationStart;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.ReviewInput;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * One appraisal as seen by its line manager ({@code hr.appraisal.review}) and HR ({@code hr.appraisal.update}):
 * goals, check-ins, manager review, peer reviewers, cancellation and the probation appraisal (BR-PPL-091/092/094).
 */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class AppraisalController {

    record GoalsRequest(List<GoalItem> goals, Integer version) {
    }

    record ReopenRequest(String reason, Integer version) {
    }

    record VersionRequest(Integer version) {
    }

    record PeersRequest(List<UUID> employmentIds) {
    }

    private final AppraisalService appraisals;

    AppraisalController(AppraisalService appraisals) {
        this.appraisals = appraisals;
    }

    @GetMapping("/appraisals/team")
    @RequiresPermission(PeoplePermissions.APPRAISAL_REVIEW)
    public List<AppraisalView> team(@RequestParam(defaultValue = "false") boolean includeClosed) {
        return appraisals.team(includeClosed);
    }

    /** PPL-P2C-05: any of hr.appraisal.view / update / review / calibrate on the employee (service check). */
    @GetMapping("/appraisals/{id}")
    @PublicEndpoint(reason = AppraisalAccess.REASON)
    public Detail detail(@PathVariable UUID id) {
        return appraisals.detail(id);
    }

    @PutMapping("/appraisals/{id}/goals")
    @RequiresPermission(PeoplePermissions.APPRAISAL_REVIEW)
    public List<GoalView> saveGoals(@PathVariable UUID id, @RequestBody GoalsRequest req) {
        return appraisals.saveGoals(id, Actor.MANAGER, req.goals(), req.version());
    }

    @PostMapping("/appraisals/{id}/goals/submit")
    @RequiresPermission(PeoplePermissions.APPRAISAL_REVIEW)
    public AppraisalView submitGoals(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return appraisals.submitGoals(id, Actor.MANAGER, req.version());
    }

    /** PPL-P2C-08: the line manager or HR reopens submitted / approved goals, with a reason. */
    @PostMapping("/appraisals/{id}/goals/reopen")
    @PublicEndpoint(reason = AppraisalAccess.MANAGE_REASON)
    public AppraisalView reopenGoals(@PathVariable UUID id, @RequestBody ReopenRequest req) {
        return appraisals.reopenGoals(id, req.reason(), req.version());
    }

    @PostMapping("/appraisals/{id}/goals/{goalId}/checkins")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.APPRAISAL_REVIEW)
    public GoalView checkin(@PathVariable UUID id, @PathVariable UUID goalId, @RequestBody CheckinInput in) {
        return appraisals.checkin(id, goalId, Actor.MANAGER, in);
    }

    @PutMapping("/appraisals/{id}/manager-review")
    @RequiresPermission(PeoplePermissions.APPRAISAL_REVIEW)
    public ReviewView saveReview(@PathVariable UUID id, @RequestBody ReviewInput in) {
        return appraisals.review(id, "MANAGER", in, false);
    }

    @PostMapping("/appraisals/{id}/manager-review/submit")
    @RequiresPermission(PeoplePermissions.APPRAISAL_REVIEW)
    public ReviewView submitReview(@PathVariable UUID id, @RequestBody ReviewInput in) {
        return appraisals.review(id, "MANAGER", in, true);
    }

    /** PPL-P2C-06: the line manager or HR names peers. */
    @PostMapping("/appraisals/{id}/peer-reviewers")
    @PublicEndpoint(reason = AppraisalAccess.MANAGE_REASON)
    public List<ReviewView> addPeers(@PathVariable UUID id, @RequestBody PeersRequest req) {
        return appraisals.addPeers(id, req.employmentIds());
    }

    /** PPL-P2C-06: withdraws a peer request not yet submitted. */
    @DeleteMapping("/appraisals/{id}/peer-reviewers/{reviewId}")
    @PublicEndpoint(reason = AppraisalAccess.MANAGE_REASON)
    public ResponseEntity<Void> removePeer(@PathVariable UUID id, @PathVariable UUID reviewId) {
        appraisals.removePeer(id, reviewId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/appraisals/{id}/cancel")
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public AppraisalView cancel(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return appraisals.cancel(id, req.version());
    }

    // ------------------------------------------------------------------------------------------- probation

    @PostMapping("/contracts/{contractId}/probation-appraisal")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public AppraisalView startProbation(@PathVariable UUID contractId, @RequestBody ProbationStart in) {
        return appraisals.startProbation(contractId, in);
    }

    @PostMapping("/appraisals/{id}/finalise")
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public AppraisalView finaliseProbation(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return appraisals.finaliseProbation(id, req.version());
    }

    @PostMapping("/appraisals/{id}/probation-result")
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public ProbationApplied probationResult(@PathVariable UUID id, @RequestBody ProbationResultInput in) {
        return appraisals.applyProbationResult(id, in);
    }
}
