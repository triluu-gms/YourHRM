package vn.yourhrm.attendance.internal.web.mss;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.mss.MssDashboardService;
import vn.yourhrm.attendance.internal.application.mss.MssDashboardService.Dashboard;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** The manager attendance dashboard (BR-ATT-081). */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance/mss")
class MssDashboardController {

    private final MssDashboardService dashboard;

    MssDashboardController(MssDashboardService dashboard) {
        this.dashboard = dashboard;
    }

    @GetMapping("/dashboard")
    @RequiresPermission(AttendancePermissions.MSS_VIEW)
    public Dashboard dashboard(@RequestParam(required = false) UUID orgUnitId,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate date) {
        return dashboard.dashboard(orgUnitId, date);
    }
}
