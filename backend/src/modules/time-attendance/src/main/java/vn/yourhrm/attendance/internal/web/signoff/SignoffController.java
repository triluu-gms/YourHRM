package vn.yourhrm.attendance.internal.web.signoff;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.signoff.TimesheetConfirmationService;
import vn.yourhrm.attendance.internal.application.signoff.TimesheetConfirmationService.AnswerInput;
import vn.yourhrm.attendance.internal.application.signoff.TimesheetConfirmationService.MyPeriod;
import vn.yourhrm.attendance.internal.application.signoff.TimesheetSignoffService;
import vn.yourhrm.attendance.internal.application.signoff.TimesheetSignoffService.SignoffView;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore.Confirmation;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore.Signoff;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Employee confirmation (BR-ATT-077) and manager sign-off (BR-ATT-078) of the monthly timesheet. */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance")
class SignoffController {

    private final TimesheetConfirmationService confirmations;
    private final TimesheetSignoffService signoffs;

    private final vn.yourhrm.attendance.internal.application.signoff.SignoffBaselineBackfill backfill; // Dev4 r3

    SignoffController(TimesheetConfirmationService confirmations, TimesheetSignoffService signoffs,
            vn.yourhrm.attendance.internal.application.signoff.SignoffBaselineBackfill backfill) {
        this.confirmations = confirmations;
        this.signoffs = signoffs;
        this.backfill = backfill;
    }

    record SignBody(UUID orgUnitId, String comment) {
    }

    record ReasonBody(String reason) {
    }

    @GetMapping("/me/timesheet-confirmations")
    @RequiresPermission(AttendancePermissions.TIMESHEET_CONFIRM)
    public List<MyPeriod> mine(@RequestParam(required = false) UUID employmentId) {
        return confirmations.mine(employmentId);
    }

    @PostMapping("/me/timesheet-confirmations/{periodId}")
    @RequiresPermission(AttendancePermissions.TIMESHEET_CONFIRM)
    public MyPeriod answer(@PathVariable UUID periodId, @RequestBody AnswerInput body) {
        return confirmations.answer(periodId, body);
    }

    @GetMapping("/attendance-periods/{periodId}/confirmations")
    @RequiresPermission(AttendancePermissions.TIMESHEET_VIEW)
    public List<Confirmation> ofPeriod(@PathVariable UUID periodId) {
        return confirmations.ofPeriod(periodId);
    }

    @GetMapping("/attendance-periods/{periodId}/signoffs")
    @RequiresPermission(AttendancePermissions.TIMESHEET_SIGNOFF)
    public SignoffView units(@PathVariable UUID periodId) {
        return signoffs.units(periodId);
    }

    @PostMapping("/attendance-periods/{periodId}/signoffs")
    @RequiresPermission(AttendancePermissions.TIMESHEET_SIGNOFF)
    public Signoff sign(@PathVariable UUID periodId, @RequestBody SignBody body) {
        return signoffs.sign(periodId, body.orgUnitId(), body.comment());
    }

    @PostMapping("/timesheet-signoffs/{id}/revoke")
    @RequiresPermission(AttendancePermissions.TIMESHEET_SIGNOFF)
    public Signoff revoke(@PathVariable UUID id, @RequestBody ReasonBody body) {
        return signoffs.revoke(id, body.reason());
    }

    // Dev4 ta-p2-r3 ------------------------------------------------------------------------------------------------

    /** D-ta-r2-dev4-02: HR closes a comment-only dispute with a reason (it no longer blocks the sign-off). */
    @PostMapping("/timesheet-confirmations/{id}/close-dispute")
    @RequiresPermission(AttendancePermissions.TIMESHEET_DISPUTE_CLOSE)
    public Confirmation closeDispute(@PathVariable UUID id, @RequestBody ReasonBody body) {
        return confirmations.closeDispute(id, body.reason());
    }

    /** D-ta-r2-dev4-05: stores the current figures as the baseline of older answers / sign-offs (run at deploy). */
    @PostMapping("/timesheet-signoffs/baseline-backfill")
    @RequiresPermission(AttendancePermissions.JOB_RUN)
    public vn.yourhrm.attendance.internal.application.signoff.SignoffBaselineBackfill.Result backfillBaseline() {
        return backfill.runByHand();
    }
    // end Dev4 ta-p2-r3
}
