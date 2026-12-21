package vn.yourhrm.recruitment.internal.hire;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.HireHandoffs;
import vn.yourhrm.recruitment.api.HireHandoffs.HandoffPackage;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.hire.HandoffStore.Handoff;
import vn.yourhrm.recruitment.internal.hire.HireService.HireCommand;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/** Hire hand-off (BR-REC-050..054), retry dashboard (NFR-REC-005) and the P3 pull endpoint (D7). */
@Entitled(CandidatePortalService.MODULE)
@RestController("recHireController")
@RequestMapping("/api/v1/recruitment")
class HireController {

    private final HireService hires;
    private final HireHandoffs handoffs;

    HireController(HireService hires, HireHandoffs handoffs) {
        this.hires = hires;
        this.handoffs = handoffs;
    }

    record ReasonRequest(String reasonCode) {
    }

    @PostMapping("/applications/{applicationId}/hire")
    @RequiresPermission(RecruitmentPermissions.HIRE_EXECUTE)
    public Handoff hire(@PathVariable UUID applicationId, @RequestBody(required = false) HireCommand cmd) {
        return hires.hire(applicationId, cmd);
    }

    @GetMapping("/hire-handoffs")
    @RequiresPermission(RecruitmentPermissions.HIRE_VIEW)
    public List<Handoff> list(@RequestParam(required = false) List<String> status,
            @RequestParam(defaultValue = "200") int limit) {
        return hires.list(status, Math.min(Math.max(limit, 1), 1000));
    }

    @GetMapping("/hire-handoffs/{hireId}")
    @RequiresPermission(RecruitmentPermissions.HIRE_VIEW)
    public Handoff get(@PathVariable UUID hireId) {
        return hires.get(hireId);
    }

    @PostMapping("/hire-handoffs/{hireId}/resend")
    @RequiresPermission(RecruitmentPermissions.HIRE_EXECUTE)
    public Handoff resend(@PathVariable UUID hireId) {
        return hires.resend(hireId);
    }

    @PostMapping("/hire-handoffs/{hireId}/amend")
    @RequiresPermission(RecruitmentPermissions.HIRE_EXECUTE)
    public Handoff amend(@PathVariable UUID hireId, @RequestBody(required = false) ReasonRequest r) {
        return hires.amend(hireId, r == null ? null : r.reasonCode());
    }

    @PostMapping("/hire-handoffs/{hireId}/withdraw")
    @RequiresPermission(RecruitmentPermissions.HIRE_EXECUTE)
    public Handoff withdraw(@PathVariable UUID hireId, @RequestBody ReasonRequest r) {
        return hires.withdraw(hireId, r.reasonCode());
    }

    @GetMapping("/hire-handoffs/{hireId}/package")
    @RequiresPermission(RecruitmentPermissions.HIRE_HANDOFF_PULL)
    public HandoffPackage pull(@PathVariable UUID hireId) {
        return handoffs.pull(hireId).orElseThrow(() -> ApiException.notFound("Hire hand-off", hireId));
    }
}
