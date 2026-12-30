package vn.yourhrm.people.internal.web.discipline;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.discipline.DisciplineSupport;
import vn.yourhrm.people.internal.application.discipline.LiabilityService;
import vn.yourhrm.people.internal.application.discipline.LiabilityService.LiabilityView;
import vn.yourhrm.people.internal.application.discipline.LiabilityService.NewLiability;
import vn.yourhrm.people.internal.application.discipline.RewardService;
import vn.yourhrm.people.internal.application.discipline.RewardService.NewReward;
import vn.yourhrm.people.internal.application.discipline.RewardService.RewardView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Material liability (BR-PPL-083) and rewards (BR-PPL-085). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class LiabilityRewardController {

    private final LiabilityService liabilities;
    private final RewardService rewards;

    LiabilityRewardController(LiabilityService liabilities, RewardService rewards) {
        this.liabilities = liabilities;
        this.rewards = rewards;
    }

    record ReasonRequest(String reason, Integer version) {
    }

    record SubmitRequest(String signatoryName, String signatoryTitle, Integer version) {
    }

    // ------------------------------------------------------------------------------------- liability

    @PostMapping("/liabilities")
    @RequiresPermission(PeoplePermissions.LIABILITY_UPDATE)
    public ResponseEntity<LiabilityView> createLiability(@RequestBody NewLiability body) {
        return ResponseEntity.status(201).body(liabilities.create(body));
    }

    /** Tenant-wide list in the caller's scope (P2C Dev8, gap 1). */
    @GetMapping("/liabilities")
    @RequiresPermission(PeoplePermissions.LIABILITY_VIEW)
    public DisciplineSupport.Page<LiabilityView> liabilityList(@RequestParam(required = false) String status,
            @RequestParam(required = false) UUID employmentId, @RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) String q, @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return liabilities.list(new DisciplineSupport.ListFilter(status, employmentId, legalEntityId, q, from, to,
                page, size));
    }

    @GetMapping("/liabilities/{id}")
    @RequiresPermission(PeoplePermissions.LIABILITY_VIEW)
    public LiabilityView liability(@PathVariable UUID id) {
        return liabilities.get(id);
    }

    @GetMapping("/employments/{employmentId}/liabilities")
    @RequiresPermission(PeoplePermissions.LIABILITY_VIEW)
    public List<LiabilityView> liabilities(@PathVariable UUID employmentId) {
        return liabilities.forEmployment(employmentId);
    }

    @PostMapping("/liabilities/{id}/submit")
    @RequiresPermission(PeoplePermissions.LIABILITY_UPDATE)
    public LiabilityView submitLiability(@PathVariable UUID id, @RequestBody SubmitRequest body) {
        return liabilities.submit(id, new LiabilityService.SubmitRequest(body.signatoryName(),
                body.signatoryTitle(), body.version()));
    }

    @PostMapping("/liabilities/{id}/cancel")
    @RequiresPermission(PeoplePermissions.LIABILITY_UPDATE)
    public LiabilityView cancelLiability(@PathVariable UUID id, @RequestBody ReasonRequest body) {
        return liabilities.cancel(id, body.reason(), body.version());
    }

    // ------------------------------------------------------------------------------------- rewards

    @GetMapping("/rewards")
    @RequiresPermission(PeoplePermissions.REWARD_VIEW)
    public List<RewardView> rewards(@RequestParam(required = false) String status,
            @RequestParam(required = false) LocalDate payMonth) {
        return rewards.list(status, payMonth);
    }

    @PostMapping("/rewards")
    @RequiresPermission(PeoplePermissions.REWARD_UPDATE)
    public ResponseEntity<RewardView> createReward(@RequestBody NewReward body) {
        return ResponseEntity.status(201).body(rewards.create(body));
    }

    @GetMapping("/employments/{employmentId}/rewards")
    @RequiresPermission(PeoplePermissions.REWARD_VIEW)
    public List<RewardView> rewardsOf(@PathVariable UUID employmentId) {
        return rewards.forEmployment(employmentId);
    }

    @PostMapping("/rewards/{id}/submit")
    @RequiresPermission(PeoplePermissions.REWARD_UPDATE)
    public RewardView submitReward(@PathVariable UUID id, @RequestBody SubmitRequest body) {
        return rewards.submit(id, new RewardService.SubmitRequest(body.signatoryName(), body.signatoryTitle(),
                body.version()));
    }

    @PostMapping("/rewards/{id}/cancel")
    @RequiresPermission(PeoplePermissions.REWARD_UPDATE)
    public RewardView cancelReward(@PathVariable UUID id, @RequestBody ReasonRequest body) {
        return rewards.cancel(id, body.reason(), body.version());
    }
}
