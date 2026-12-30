package vn.yourhrm.recruitment.internal.pipeline;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.CandidateInput;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationIntake.IntakeRequest;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationIntake.IntakeResult;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationService.ApplicationPage;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationService.ApplicationView;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationService.HistoryEntry;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationService.ListQuery;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Applications (BR-REC-020, 026..032): recruiter intake, lists, stage moves, reject / withdraw with reason codes, bulk
 * actions, stage history. {@code /assigned/...} serves hiring managers and interviewers (assigned openings only).
 */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment")
class ApplicationController {

    static final int MAX_BULK = 200;

    private final ApplicationIntake intake;
    private final ApplicationService applications;

    ApplicationController(ApplicationIntake intake, ApplicationService applications) {
        this.intake = intake;
        this.applications = applications;
    }

    /** A recruiter adds a candidate (existing, or new from {@code candidate}) to an opening. */
    record IntakeBody(UUID candidateId, @Valid CandidateBody candidate, @NotNull UUID openingId, String sourceChannel,
            UUID jobPostingId, UUID internalEmploymentId, Map<String, Object> screeningAnswers) {
    }

    record CandidateBody(@Size(max = 100) String familyName, @Size(max = 100) String middleName,
            @Size(max = 100) String givenName, @Size(max = 300) String fullName, java.time.LocalDate birthDate,
            @Size(max = 20) String genderCode, @Size(min = 2, max = 2) String nationalityCode,
            @jakarta.validation.constraints.Email @Size(max = 254) String email, @Size(max = 30) String phone,
            @Size(max = 500) String address, Map<String, Object> profile, List<String> skills, List<String> tags,
            java.math.BigDecimal expectedSalaryAmount, String expectedSalaryBasis, Integer noticePeriodDays) {

        CandidateInput input() {
            return new CandidateInput(familyName, middleName, givenName, fullName, birthDate, genderCode,
                    nationalityCode, email, phone, address, profile, skills, tags, expectedSalaryAmount,
                    expectedSalaryBasis, noticePeriodDays, null);
        }
    }

    record MoveBody(@NotNull UUID stageId, @Size(max = 40) String reasonCode, Integer version) {
    }

    record ReasonBody(@NotBlank @Size(max = 40) String reasonCode, Integer version) {
    }

    record HoldBody(boolean onHold, @Size(max = 40) String reasonCode, Integer version) {
    }

    record ReopenBody(String stageType, @Size(max = 40) String reasonCode, Integer version) {
    }

    /** Bulk move / reject / withdraw (BR-REC-029); every application is processed on its own. */
    record BulkBody(@NotBlank String action, @NotEmpty @Size(max = MAX_BULK) List<UUID> applicationIds, UUID stageId,
            @Size(max = 40) String reasonCode) {
    }

    record BulkItem(UUID applicationId, boolean ok, String errorCode, String message) {
    }

    record BulkResult(int succeeded, int failed, List<BulkItem> items) {
    }

    @PostMapping("/applications")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_MANAGE)
    public ResponseEntity<IntakeResult> create(@Valid @RequestBody IntakeBody b) {
        applicationsScopeCheck(b.openingId());
        IntakeResult r = intake.submit(new IntakeRequest(b.candidateId(),
                b.candidate() == null ? null : b.candidate().input(), b.openingId(),
                b.sourceChannel() == null ? "MANUAL" : b.sourceChannel(), b.jobPostingId(), null,
                b.internalEmploymentId(), b.screeningAnswers(), false));
        return ResponseEntity.created(URI.create("/api/v1/recruitment/applications/" + r.applicationId())).body(r);
    }

    @GetMapping("/applications")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_VIEW)
    public ApplicationPage list(@RequestParam(required = false) UUID openingId,
            @RequestParam(required = false) UUID candidateId, @RequestParam(required = false) UUID stageId,
            @RequestParam(required = false) String status, @RequestParam(required = false) Boolean knockout,
            @RequestParam(required = false) String source, @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return applications.list(new ListQuery(openingId, candidateId, stageId, status, knockout, source, limit,
                offset), false);
    }

    @GetMapping("/applications/{id}")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_VIEW)
    public ApplicationView get(@PathVariable UUID id) {
        return applications.get(id, false);
    }

    @GetMapping("/applications/{id}/history")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_VIEW)
    public List<HistoryEntry> history(@PathVariable UUID id) {
        return applications.history(id, false);
    }

    @PostMapping("/applications/{id}/move")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_MANAGE)
    public ApplicationView move(@PathVariable UUID id, @Valid @RequestBody MoveBody b) {
        return applications.move(id, b.stageId(), b.reasonCode(), b.version(), false);
    }

    @PostMapping("/applications/{id}/reject")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_MANAGE)
    public ApplicationView reject(@PathVariable UUID id, @Valid @RequestBody ReasonBody b) {
        return applications.reject(id, b.reasonCode(), b.version(), false);
    }

    @PostMapping("/applications/{id}/withdraw")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_MANAGE)
    public ApplicationView withdraw(@PathVariable UUID id, @Valid @RequestBody ReasonBody b) {
        return applications.withdraw(id, b.reasonCode(), b.version(), false);
    }

    @PostMapping("/applications/{id}/hold")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_MANAGE)
    public ApplicationView hold(@PathVariable UUID id, @Valid @RequestBody HoldBody b) {
        return applications.hold(id, b.onHold(), b.reasonCode(), b.version());
    }

    @PostMapping("/applications/{id}/reopen")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_MANAGE)
    public ApplicationView reopen(@PathVariable UUID id, @Valid @RequestBody ReopenBody b) {
        return applications.reopen(id, b.stageType(), b.reasonCode(), b.version());
    }

    @PostMapping("/applications/bulk")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_MANAGE)
    public BulkResult bulk(@Valid @RequestBody BulkBody b) {
        if (!List.of("MOVE", "REJECT", "WITHDRAW").contains(b.action())) {
            throw ApiException.unprocessable("invalid-bulk-action", "Action must be MOVE, REJECT or WITHDRAW");
        }
        if ("MOVE".equals(b.action()) && b.stageId() == null) {
            throw ApiException.unprocessable("stage-required", "stageId is required to move");
        }
        List<BulkItem> items = new ArrayList<>();
        for (UUID id : b.applicationIds().stream().distinct().toList()) {
            try {
                switch (b.action()) {
                    case "MOVE" -> applications.move(id, b.stageId(), b.reasonCode(), null, true);
                    case "REJECT" -> applications.reject(id, b.reasonCode(), null, true);
                    default -> applications.withdraw(id, b.reasonCode(), null, true);
                }
                items.add(new BulkItem(id, true, null, null));
            } catch (ApiException e) {
                items.add(new BulkItem(id, false, e.code(), e.getMessage()));
            }
        }
        int ok = (int) items.stream().filter(BulkItem::ok).count();
        return new BulkResult(ok, items.size() - ok, items);
    }

    // ---------------------------------------------------------------------------- hiring managers / interviewers

    @GetMapping("/assigned/applications")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_VIEW_ASSIGNED)
    public ApplicationPage assigned(@RequestParam(required = false) UUID openingId,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return applications.list(new ListQuery(openingId, null, null, status, null, null, limit, offset), true);
    }

    @GetMapping("/assigned/applications/{id}")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_VIEW_ASSIGNED)
    public ApplicationView assignedOne(@PathVariable UUID id) {
        return applications.get(id, true);
    }

    @GetMapping("/assigned/applications/{id}/history")
    @RequiresPermission(RecruitmentPermissions.APPLICATION_VIEW_ASSIGNED)
    public List<HistoryEntry> assignedHistory(@PathVariable UUID id) {
        return applications.history(id, true);
    }

    private void applicationsScopeCheck(UUID openingId) {
        applications.requireOpeningManageable(openingId);
    }
}
