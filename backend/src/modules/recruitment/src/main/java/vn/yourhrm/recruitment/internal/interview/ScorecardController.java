package vn.yourhrm.recruitment.internal.interview;

import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.interview.ScorecardService.ScorecardInput;
import vn.yourhrm.recruitment.internal.interview.ScorecardService.ScorecardList;
import vn.yourhrm.recruitment.internal.interview.ScorecardService.ScorecardView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Interview scorecards: the panelist's own (draft, submit) and the list with the blind rule (BR-REC-036). */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment")
class ScorecardController {

    private final ScorecardService scorecards;

    ScorecardController(ScorecardService scorecards) {
        this.scorecards = scorecards;
    }

    /** Recruiters / HR with {@code rec.scorecard.view} in scope: every submitted scorecard. */
    @GetMapping("/interviews/{id}/scorecards")
    @RequiresPermission(RecruitmentPermissions.SCORECARD_VIEW)
    public ScorecardList list(@PathVariable UUID id) {
        return scorecards.list(id);
    }

    /** A panelist: their own scorecard, and the others' once theirs is submitted (when blind). */
    @GetMapping("/my/interviews/{id}/scorecards")
    @RequiresPermission(RecruitmentPermissions.SCORECARD_SUBMIT)
    public ScorecardList listMine(@PathVariable UUID id) {
        return scorecards.list(id);
    }

    @PutMapping("/my/interviews/{id}/scorecard")
    @RequiresPermission(RecruitmentPermissions.SCORECARD_SUBMIT)
    public ScorecardView save(@PathVariable UUID id, @RequestBody ScorecardInput in) {
        return scorecards.save(id, in);
    }

    @PostMapping("/my/interviews/{id}/scorecard/submit")
    @RequiresPermission(RecruitmentPermissions.SCORECARD_SUBMIT)
    public ScorecardView submit(@PathVariable UUID id, @RequestBody ScorecardInput in) {
        return scorecards.submit(id, in);
    }
}
