package vn.yourhrm.attendance.internal.web.mss;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.mss.TeamCalendarService;
import vn.yourhrm.attendance.internal.application.mss.TeamCalendarService.MinStaffingInput;
import vn.yourhrm.attendance.internal.application.mss.TeamCalendarService.TeamCalendar;
import vn.yourhrm.attendance.internal.infra.mss.TeamCalendarStore.MinStaffing;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** The team absence calendar (BR-ATT-069): manager / HR view in scope, the employee's own team, minimum staffing. */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance")
class TeamCalendarController {

    private final TeamCalendarService calendar;

    TeamCalendarController(TeamCalendarService calendar) {
        this.calendar = calendar;
    }

    @GetMapping("/team-calendar")
    @RequiresPermission(AttendancePermissions.TEAM_CALENDAR_VIEW)
    public TeamCalendar calendar(@RequestParam(required = false) UUID orgUnitId,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return calendar.calendar(orgUnitId, from, to);
    }

    @GetMapping("/me/team-calendar")
    @RequiresPermission(AttendancePermissions.ESS_VIEW)
    public TeamCalendar mine(@RequestParam(required = false) UUID employmentId,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return calendar.myTeam(employmentId, from, to);
    }

    @GetMapping("/team-min-staffing")
    @RequiresPermission(AttendancePermissions.TEAM_CALENDAR_CONFIG)
    public List<MinStaffing> minStaffing(@RequestParam(required = false) UUID orgUnitId) {
        return calendar.minStaffing(orgUnitId);
    }

    @PostMapping("/team-min-staffing")
    @RequiresPermission(AttendancePermissions.TEAM_CALENDAR_CONFIG)
    @ResponseStatus(HttpStatus.CREATED)
    public MinStaffing setMinStaffing(@RequestBody MinStaffingInput body) {
        return calendar.setMinStaffing(body);
    }

    @DeleteMapping("/team-min-staffing/{id}")
    @RequiresPermission(AttendancePermissions.TEAM_CALENDAR_CONFIG)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMinStaffing(@PathVariable UUID id) {
        calendar.deleteMinStaffing(id);
    }
}
