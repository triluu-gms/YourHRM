package vn.yourhrm.people.internal.web.mss;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.ApprovalDelegations.Create;
import vn.yourhrm.people.api.ApprovalDelegations.Delegation;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.ChangeResult;
import vn.yourhrm.people.internal.application.mss.MssService;
import vn.yourhrm.people.internal.application.mss.MssService.Change;
import vn.yourhrm.people.internal.application.mss.MssService.Team;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Dev1 ppl-p2, BR-PPL-121 / 122: manager self-service (my team, org chart, initiate a change, delegate approvals). */
@Baseline("baseline.people.master")
@RestController
@RequestMapping("/api/v1/people/mss")
class MssController {

    private final MssService mss;

    MssController(MssService mss) {
        this.mss = mss;
    }

    record ChangeBody(@NotBlank String reasonCode, @NotNull LocalDate effectiveDate, UUID orgUnitId, UUID positionId,
            UUID jobTitleId, UUID gradeId, UUID managerEmploymentId, UUID locationId,
            @Size(max = 2000) String comment) {
    }

    record DelegationBody(@NotNull UUID delegateUserId, Set<String> processTypeCodes, Boolean includePending,
            @NotNull LocalDate validFrom, @NotNull LocalDate validTo, @NotBlank @Size(max = 1000) String reason) {
    }

    @GetMapping("/team")
    @RequiresPermission(PeoplePermissions.MSS_TEAM_VIEW)
    public Team team(@RequestParam(defaultValue = "false") boolean all,
            @RequestParam(required = false) LocalDate asOf) {
        return mss.team(all, asOf);
    }

    @PostMapping("/team/{employmentId}/changes")
    @RequiresPermission(PeoplePermissions.MSS_CHANGE_INITIATE)
    public ChangeResult initiate(@PathVariable UUID employmentId, @Valid @RequestBody ChangeBody b) {
        return mss.initiate(employmentId, new Change(b.reasonCode(), b.effectiveDate(), b.orgUnitId(), b.positionId(),
                b.jobTitleId(), b.gradeId(), b.managerEmploymentId(), b.locationId(), b.comment()));
    }

    @GetMapping("/delegations")
    @RequiresPermission(PeoplePermissions.MSS_DELEGATION_MANAGE)
    public Map<String, Object> delegations() {
        return Map.of("available", mss.delegationAvailable(), "items", mss.delegations());
    }

    @PostMapping("/delegations")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.MSS_DELEGATION_MANAGE)
    public Delegation delegate(@Valid @RequestBody DelegationBody b) {
        return mss.delegate(new Create(b.delegateUserId(), b.processTypeCodes(), Boolean.TRUE.equals(b.includePending()),
                b.validFrom(), b.validTo(), b.reason()));
    }

    @PostMapping("/delegations/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(PeoplePermissions.MSS_DELEGATION_MANAGE)
    public void revoke(@PathVariable UUID id) {
        mss.revoke(id);
    }

    /** Reasons a manager may initiate (the change dialog). */
    @GetMapping("/change-reasons")
    @RequiresPermission(PeoplePermissions.MSS_CHANGE_INITIATE)
    public List<String> reasons() {
        return MssService.MANAGER_REASONS.stream().sorted().toList();
    }
}
