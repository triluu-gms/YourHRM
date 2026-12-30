package vn.yourhrm.people.internal.web.appraisal;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.AppraisalView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.GoalView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.ReviewView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.Actor;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.CheckinInput;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.Detail;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.GoalItem;
import vn.yourhrm.people.internal.application.appraisal.AppraisalService.ReviewInput;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** My appraisals (ESS, SELF scope): goals, check-ins, self review, peer reviews I was asked for, acknowledgement. */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people/me")
class EssAppraisalController {

    record GoalsRequest(List<GoalItem> goals, Integer version) {
    }

    record VersionRequest(Integer version) {
    }

    record AcknowledgeRequest(String comment) {
    }

    private final AppraisalService appraisals;

    EssAppraisalController(AppraisalService appraisals) {
        this.appraisals = appraisals;
    }

    @GetMapping("/appraisals")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<AppraisalView> mine() {
        return appraisals.mine();
    }

    @GetMapping("/appraisals/{id}")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public Detail detail(@PathVariable UUID id) {
        return appraisals.myDetail(id);
    }

    @PutMapping("/appraisals/{id}/goals")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public List<GoalView> saveGoals(@PathVariable UUID id, @RequestBody GoalsRequest req) {
        return appraisals.saveGoals(id, Actor.SELF, req.goals(), req.version());
    }

    @PostMapping("/appraisals/{id}/goals/submit")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public AppraisalView submitGoals(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return appraisals.submitGoals(id, Actor.SELF, req.version());
    }

    @PostMapping("/appraisals/{id}/goals/{goalId}/checkins")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public GoalView checkin(@PathVariable UUID id, @PathVariable UUID goalId, @RequestBody CheckinInput in) {
        return appraisals.checkin(id, goalId, Actor.SELF, in);
    }

    @PutMapping("/appraisals/{id}/self-review")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public ReviewView saveSelfReview(@PathVariable UUID id, @RequestBody ReviewInput in) {
        return appraisals.review(id, "SELF", in, false);
    }

    @PostMapping("/appraisals/{id}/self-review/submit")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public ReviewView submitSelfReview(@PathVariable UUID id, @RequestBody ReviewInput in) {
        return appraisals.review(id, "SELF", in, true);
    }

    @PostMapping("/appraisals/{id}/acknowledge")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public AppraisalView acknowledge(@PathVariable UUID id, @RequestBody(required = false) AcknowledgeRequest req) {
        return appraisals.acknowledge(id, req == null ? null : req.comment());
    }

    /** Active KPIs for the goal proposal (PPL-P2C-05). */
    @GetMapping("/kpis")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public List<AppraisalService.EssKpi> kpis() {
        return appraisals.essKpis();
    }

    /** Company and own-unit goals of the cycle to cascade from (PPL-P2C-05). */
    @GetMapping("/appraisals/{id}/cycle-goals")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public List<GoalView> cycleGoals(@PathVariable UUID id) {
        return appraisals.myCycleGoals(id);
    }

    @GetMapping("/peer-reviews")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<Map<String, Object>> peerReviews() {
        return appraisals.myPeerReviews();
    }

    /** PPL-P2C-06: one peer review asked of the user, with the minimum context to write it. */
    @GetMapping("/peer-reviews/{reviewId}")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public AppraisalService.PeerReviewContext peerReview(@PathVariable UUID reviewId) {
        return appraisals.myPeerReview(reviewId);
    }

    @PutMapping("/appraisals/{id}/peer-review")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public ReviewView savePeerReview(@PathVariable UUID id, @RequestBody ReviewInput in) {
        return appraisals.review(id, "PEER", in, false);
    }

    @PostMapping("/appraisals/{id}/peer-review/submit")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public ReviewView submitPeerReview(@PathVariable UUID id, @RequestBody ReviewInput in) {
        return appraisals.review(id, "PEER", in, true);
    }
}
