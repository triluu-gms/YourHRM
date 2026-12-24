package vn.yourhrm.recruitment.internal.referral;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.referral.ReferralService.MyReferral;
import vn.yourhrm.recruitment.internal.referral.ReferralService.ProgramCommand;
import vn.yourhrm.recruitment.internal.referral.ReferralService.ProgramView;
import vn.yourhrm.recruitment.internal.referral.ReferralService.ReferralView;
import vn.yourhrm.recruitment.internal.referral.ReferralService.SubmitCommand;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.time.BusinessClock;

/** Referral programmes, ESS submission with a masked status, HR handling (BR-REC-055..057). */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment")
class ReferralController {

    private final ReferralService referrals;
    private final BusinessClock clock;

    ReferralController(ReferralService referrals, BusinessClock clock) {
        this.referrals = referrals;
        this.clock = clock;
    }

    record ReasonRequest(String reason) {
    }

    @GetMapping("/referral-programs")
    @RequiresPermission(RecruitmentPermissions.REFERRAL_PROGRAM_VIEW)
    public List<ProgramView> programs() {
        return referrals.programs(false);
    }

    /** ESS: the programmes running today. */
    @GetMapping("/referral-programs/active")
    @RequiresPermission(RecruitmentPermissions.REFERRAL_SUBMIT)
    public List<ProgramView> activePrograms() {
        return referrals.programs(true);
    }

    @PutMapping("/referral-programs/{code}")
    @RequiresPermission(RecruitmentPermissions.REFERRAL_PROGRAM_UPDATE)
    public ProgramView saveProgram(@PathVariable String code, @RequestBody ProgramCommand cmd) {
        return referrals.saveProgram(code, cmd);
    }

    @PostMapping("/referrals")
    @RequiresPermission(RecruitmentPermissions.REFERRAL_SUBMIT)
    public MyReferral submit(@RequestBody SubmitCommand cmd) {
        return referrals.submit(cmd);
    }

    @GetMapping("/referrals/mine")
    @RequiresPermission(RecruitmentPermissions.REFERRAL_SUBMIT)
    public List<MyReferral> mine() {
        return referrals.mine();
    }

    @GetMapping("/referrals")
    @RequiresPermission(RecruitmentPermissions.REFERRAL_VIEW)
    public List<ReferralView> list(@RequestParam(required = false) String status) {
        return referrals.list(status);
    }

    @GetMapping("/referrals/{id}")
    @RequiresPermission(RecruitmentPermissions.REFERRAL_VIEW)
    public ReferralView get(@PathVariable UUID id) {
        return referrals.get(id);
    }

    @PostMapping("/referrals/{id}/accept")
    @RequiresPermission(RecruitmentPermissions.REFERRAL_UPDATE)
    public ReferralView accept(@PathVariable UUID id) {
        return referrals.accept(id);
    }

    @PostMapping("/referrals/{id}/reject")
    @RequiresPermission(RecruitmentPermissions.REFERRAL_UPDATE)
    public ReferralView reject(@PathVariable UUID id, @RequestBody ReasonRequest r) {
        return referrals.reject(id, r.reason());
    }

    /** DAYS_AFTER_START qualification (stand-in for the nightly job, D-rec-dev4-09). */
    @PostMapping("/referrals/qualify-due")
    @RequiresPermission(RecruitmentPermissions.REFERRAL_UPDATE)
    public Map<String, Integer> qualifyDue(@RequestParam(required = false) LocalDate asOf) {
        return Map.of("qualified", referrals.qualifyDue(asOf == null ? clock.today() : asOf));
    }
}
