package vn.yourhrm.recruitment.internal.interview;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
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
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.interview.InterviewService.CreateCommand;
import vn.yourhrm.recruitment.internal.interview.InterviewService.InterviewView;
import vn.yourhrm.recruitment.internal.interview.InterviewService.Outcome;
import vn.yourhrm.recruitment.internal.interview.InterviewService.PanelInput;
import vn.yourhrm.recruitment.internal.interview.InterviewService.Slot;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Interviews and their panels (BR-REC-033..035, 039; P13 "my interviews"). */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment")
class InterviewController {

    private final InterviewService interviews;

    InterviewController(InterviewService interviews) {
        this.interviews = interviews;
    }

    record CreateRequest(Integer roundNo, @NotNull String interviewType, Instant startAt, Instant endAt,
            Integer durationMinutes, String locationText, String meetingUrl, String scorecardTemplateCode,
            List<PanelInput> panel, List<Slot> proposedSlots) {
    }

    record SlotRequest(@NotNull Instant startAt, Instant endAt, Integer durationMinutes) {
    }

    record ReasonRequest(String reasonCode) {
    }

    record NoShowRequest(String party) {
    }

    record ResponseRequest(@NotNull String response) {
    }

    record SlotsRequest(List<Slot> slots) {
    }

    record SelectSlotRequest(@NotNull Instant start) {
    }

    record FreeSlotsRequest(List<UUID> panelUserIds, @NotNull LocalDate from, @NotNull LocalDate to,
            Integer durationMinutes, LocalTime dayStart, LocalTime dayEnd) {
    }

    @GetMapping("/applications/{applicationId}/interviews")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_VIEW)
    public List<InterviewView> list(@PathVariable UUID applicationId) {
        return interviews.forApplication(applicationId);
    }

    @PostMapping("/applications/{applicationId}/interviews")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_MANAGE)
    public ResponseEntity<Outcome> create(@PathVariable UUID applicationId, @Valid @RequestBody CreateRequest r) {
        return ResponseEntity.status(201).body(interviews.create(new CreateCommand(applicationId, r.roundNo(),
                r.interviewType(), r.startAt(), r.endAt(), r.durationMinutes(), r.locationText(), r.meetingUrl(),
                r.scorecardTemplateCode(), r.panel(), r.proposedSlots())));
    }

    /** Free slots of the panel (calendar free/busy, T&amp;A holidays; BR-REC-033 "S"). */
    @PostMapping("/applications/{applicationId}/interview-slots")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_MANAGE)
    public List<Slot> freeSlots(@PathVariable UUID applicationId, @Valid @RequestBody FreeSlotsRequest r) {
        return interviews.freeSlots(applicationId, r.panelUserIds(), r.from(), r.to(),
                r.durationMinutes() == null ? 60 : r.durationMinutes(), r.dayStart(), r.dayEnd());
    }

    /** Recruiters in scope (or the interview's panelists holding the view permission). */
    @GetMapping("/interviews/{id}")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_VIEW)
    public InterviewView get(@PathVariable UUID id) {
        return interviews.get(id);
    }

    @GetMapping("/interviews/{id}/history")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_VIEW)
    public List<InterviewView> history(@PathVariable UUID id) {
        return interviews.history(id);
    }

    /** One interview the current user sits on (panelists without the recruiter's view permission). */
    @GetMapping("/my/interviews/{id}")
    @RequiresPermission(RecruitmentPermissions.SCORECARD_SUBMIT)
    public InterviewView getMine(@PathVariable UUID id) {
        return interviews.get(id);
    }

    @PostMapping("/interviews/{id}/reschedule")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_MANAGE)
    public Outcome reschedule(@PathVariable UUID id, @Valid @RequestBody SlotRequest r) {
        return interviews.reschedule(id, r.startAt(), r.endAt(), r.durationMinutes());
    }

    @PostMapping("/interviews/{id}/cancel")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_MANAGE)
    public InterviewView cancel(@PathVariable UUID id, @RequestBody ReasonRequest r) {
        return interviews.cancel(id, r.reasonCode());
    }

    @PostMapping("/interviews/{id}/no-show")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_MANAGE)
    public InterviewView noShow(@PathVariable UUID id, @RequestBody(required = false) NoShowRequest r) {
        return interviews.noShow(id, r == null ? null : r.party());
    }

    @PostMapping("/interviews/{id}/complete")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_MANAGE)
    public InterviewView complete(@PathVariable UUID id) {
        return interviews.complete(id);
    }

    @PutMapping("/interviews/{id}/proposed-slots")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_MANAGE)
    public InterviewView proposeSlots(@PathVariable UUID id, @RequestBody SlotsRequest r) {
        return interviews.proposeSlots(id, r.slots());
    }

    /** The candidate's choice among the proposed slots, recorded on their behalf (BR-REC-034). */
    @PostMapping("/interviews/{id}/select-slot")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_MANAGE)
    public Outcome selectSlot(@PathVariable UUID id, @Valid @RequestBody SelectSlotRequest r) {
        return interviews.selectSlot(id, r.start());
    }

    record LinkResponse(String link) {
    }

    /** A candidate portal link to pick one of the proposed slots, to pass on to the candidate (D-rec-dev3-02). */
    @PostMapping("/interviews/{id}/portal-link")
    @RequiresPermission(RecruitmentPermissions.INTERVIEW_MANAGE)
    public LinkResponse portalLink(@PathVariable UUID id) {
        return new LinkResponse(interviews.portalLink(id));
    }

    /** The current user's answer to the invitation (panel members only). */
    @PostMapping("/interviews/{id}/response")
    @RequiresPermission(RecruitmentPermissions.SCORECARD_SUBMIT)
    public InterviewView respond(@PathVariable UUID id, @Valid @RequestBody ResponseRequest r) {
        return interviews.respond(id, r.response());
    }

    /** Interviews the current user sits on, upcoming or with a scorecard still due (P13). */
    @GetMapping("/my/interviews")
    @RequiresPermission(RecruitmentPermissions.SCORECARD_SUBMIT)
    public List<InterviewView> mine(@RequestParam(required = false) Instant from) {
        return interviews.mine(from == null ? Instant.now().minusSeconds(86_400) : from);
    }
}
