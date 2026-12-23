package vn.yourhrm.attendance.internal.web.leave;

import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.leave.SiSickLeaveTracker;
import vn.yourhrm.attendance.internal.application.leave.SiSickLeaveTracker.Usage;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.time.BusinessClock;

/** SI sick days used against the SI entitlement in a calendar year (BR-ATT-064): HR view and the employee's own. */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance")
class SiSickLeaveController {

    private final SiSickLeaveTracker tracker;
    private final BusinessClock clock;

    SiSickLeaveController(SiSickLeaveTracker tracker, BusinessClock clock) {
        this.tracker = tracker;
        this.clock = clock;
    }

    @GetMapping("/employments/{employmentId}/si-sick-usage")
    @RequiresPermission(AttendancePermissions.LEAVE_BALANCE_VIEW)
    public Usage usage(@PathVariable UUID employmentId, @RequestParam(required = false) Integer year) {
        return tracker.usage(employmentId, year == null ? clock.today().getYear() : year);
    }

    @GetMapping("/me/si-sick-usage")
    @RequiresPermission(AttendancePermissions.ESS_VIEW)
    public Usage mine(@RequestParam(required = false) UUID employmentId,
            @RequestParam(required = false) Integer year) {
        return tracker.myUsage(employmentId, year == null ? clock.today().getYear() : year);
    }
}
