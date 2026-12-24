package vn.yourhrm.attendance.internal.web.ess;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.ess.AttendanceEssService;
import vn.yourhrm.attendance.internal.application.ess.EssRequestService;
import vn.yourhrm.attendance.internal.application.ess.EssRequestService.MyOvertimeInput;
import vn.yourhrm.attendance.internal.application.overtime.OvertimeService.Outcome;
import vn.yourhrm.attendance.internal.application.overtime.OvertimeService.RequestView;
import vn.yourhrm.attendance.internal.application.timesheet.CorrectionService.RequestInput;
import vn.yourhrm.attendance.internal.infra.timesheet.TimesheetStore.CorrectionRow;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Requests of employee self-service (BR-ATT-036 / BR-ATT-040, BRD review 2026-12-07 Q5): the employee is always the
 * caller; {@code employmentId} only picks one of the caller's own concurrent employments.
 */
@RestController
@Entitled("module.att")
@RequestMapping("/api/v1/attendance/me")
class EssRequestController {

    private final EssRequestService requests;

    EssRequestController(EssRequestService requests) {
        this.requests = requests;
    }

    record MyCorrectionRequest(UUID employmentId, @NotNull LocalDate workDate, @NotNull String correctionType,
            Instant requestedIn, Instant requestedOut, String requestedCode, String reasonCode,
            @Size(max = 1000) String reasonText, @Size(max = 10) List<UUID> attachmentDocumentIds) {
    }

    record MyOvertimeRequest(UUID employmentId, @NotNull LocalDate workDate, @NotNull LocalTime startTime,
            @NotNull LocalTime endTime, @Size(max = 1000) String reason) {
    }

    record DeclineRequest(@Size(max = 1000) String reason) {
    }

    /** Codes I may ask for in a correction (CODE_CHANGE): work, business trip, WFH. */
    @GetMapping("/requestable-codes")
    @RequiresPermission(AttendancePermissions.TIMESHEET_CORRECTION_REQUEST)
    public List<AttendanceEssService.Label> requestableCodes(@RequestParam(required = false) String lang) {
        return requests.requestableCodes(lang);
    }

    /** A correction of one of my days (missing / wrong punch, forgotten check-in, client site, CT / WFH code). */
    @PostMapping("/timesheet-corrections")
    @RequiresPermission(AttendancePermissions.TIMESHEET_CORRECTION_REQUEST)
    public ResponseEntity<CorrectionRow> requestCorrection(@Valid @RequestBody MyCorrectionRequest r) {
        return ResponseEntity.status(201).body(requests.requestCorrection(r.employmentId(), new RequestInput(
                r.workDate(), r.correctionType(), r.requestedIn(), r.requestedOut(), r.requestedCode(),
                r.reasonCode(), r.reasonText(), r.attachmentDocumentIds())));
    }

    @GetMapping("/overtime-requests")
    @RequiresPermission(AttendancePermissions.ESS_VIEW)
    public List<RequestView> overtimeRequests(@RequestParam(required = false) UUID employmentId,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return requests.overtimeRequests(employmentId, from, to);
    }

    // Dev3 ta-p2-r2 (D-ta-dev3-05): cap warnings of my detected overtime drafts (read-only)
    @GetMapping("/overtime-requests/cap-warnings")
    @RequiresPermission(AttendancePermissions.ESS_VIEW)
    public List<vn.yourhrm.attendance.internal.application.overtime.OvertimeService.CapWarnings> overtimeCapWarnings(
            @RequestParam(required = false) UUID employmentId,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return requests.overtimeCapWarnings(employmentId, from, to);
    }
    // end Dev3 ta-p2-r2

    /** Self-registered overtime, with my consent, submitted at once (422 with the findings when a check blocks). */
    @PostMapping("/overtime-requests")
    @RequiresPermission(AttendancePermissions.OVERTIME_REQUEST)
    public ResponseEntity<Outcome> registerOvertime(@Valid @RequestBody MyOvertimeRequest r) {
        return ResponseEntity.status(201).body(requests.registerOvertime(new MyOvertimeInput(r.employmentId(),
                r.workDate(), r.startTime(), r.endTime(), r.reason())));
    }

    /** My consent to overtime a manager planned; then it is submitted (findings returned when a check blocks). */
    @PostMapping("/overtime-requests/{id}/consent")
    @RequiresPermission(AttendancePermissions.OVERTIME_CONSENT)
    public Outcome consent(@PathVariable UUID id) {
        return requests.consent(id);
    }

    /** I decline overtime a manager planned (the draft is cancelled). */
    @PostMapping("/overtime-requests/{id}/decline")
    @RequiresPermission(AttendancePermissions.OVERTIME_CONSENT)
    public RequestView decline(@PathVariable UUID id, @Valid @RequestBody(required = false) DeclineRequest r) {
        return requests.decline(id, r == null ? null : r.reason());
    }
}
