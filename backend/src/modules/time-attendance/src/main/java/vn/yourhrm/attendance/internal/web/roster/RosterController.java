package vn.yourhrm.attendance.internal.web.roster;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.LocalDate;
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
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.roster.RosterService;
import vn.yourhrm.attendance.internal.application.roster.RosterService.CopyResult;
import vn.yourhrm.attendance.internal.application.roster.RosterService.LineInput;
import vn.yourhrm.attendance.internal.application.roster.RosterService.LineKey;
import vn.yourhrm.attendance.internal.application.roster.RosterService.LinesInput;
import vn.yourhrm.attendance.internal.application.roster.RosterService.RosterInput;
import vn.yourhrm.attendance.internal.application.roster.RosterService.RosterSummary;
import vn.yourhrm.attendance.internal.application.roster.RosterService.RosterView;
import vn.yourhrm.attendance.internal.application.roster.RosterService.ValidationView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Rosters (phân ca) per org unit / location for a period: plan, copy, validate, publish (BR-ATT-017/018). */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance")
class RosterController {

    private final RosterService rosters;

    RosterController(RosterService rosters) {
        this.rosters = rosters;
    }

    record CreateRequest(@NotNull UUID legalEntityId, @NotNull UUID orgUnitId, UUID locationId,
            @NotNull LocalDate periodStart, @NotNull LocalDate periodEnd, @NotBlank @Size(max = 200) String name) {
    }

    record CopyRequest(@NotNull LocalDate periodStart, @Size(max = 200) String name) {
    }

    record FillRequest(@NotNull Integer version, List<UUID> employmentIds) {
    }

    record LinesRequest(@NotNull Integer version, @Size(max = 5000) List<LineInput> lines,
            @Size(max = 5000) List<LineKey> remove, @Size(max = 1000) String overrideReason) {
    }

    record PublishRequest(@NotNull Integer version, @Size(max = 1000) String overrideReason) {
    }

    record CancelRequest(@NotNull Integer version, @NotBlank @Size(max = 1000) String reason) {
    }

    @GetMapping("/rosters")
    @RequiresPermission(AttendancePermissions.ROSTER_VIEW)
    public List<RosterSummary> list(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) UUID orgUnitId, @RequestParam(required = false) String status,
            @RequestParam LocalDate from, @RequestParam LocalDate to) {
        return rosters.list(legalEntityId, orgUnitId, status, from, to);
    }

    @PostMapping("/rosters")
    @RequiresPermission(AttendancePermissions.ROSTER_UPDATE)
    public ResponseEntity<RosterView> create(@Valid @RequestBody CreateRequest req) {
        RosterView v = rosters.create(new RosterInput(req.legalEntityId(), req.orgUnitId(), req.locationId(),
                req.periodStart(), req.periodEnd(), req.name()));
        return ResponseEntity.created(URI.create("/api/v1/attendance/rosters/" + v.roster().id())).body(v);
    }

    @GetMapping("/rosters/{id}")
    @RequiresPermission(AttendancePermissions.ROSTER_VIEW)
    public RosterView get(@PathVariable UUID id) {
        return rosters.get(id);
    }

    @PostMapping("/rosters/{id}/copy")
    @RequiresPermission(AttendancePermissions.ROSTER_UPDATE)
    public ResponseEntity<CopyResult> copy(@PathVariable UUID id, @Valid @RequestBody CopyRequest req) {
        CopyResult r = rosters.copy(id, req.periodStart(), req.name());
        return ResponseEntity.created(URI.create("/api/v1/attendance/rosters/" + r.roster().roster().id())).body(r);
    }

    @PostMapping("/rosters/{id}/fill")
    @RequiresPermission(AttendancePermissions.ROSTER_UPDATE)
    public RosterView fill(@PathVariable UUID id, @Valid @RequestBody FillRequest req) {
        return rosters.fill(id, req.employmentIds(), req.version());
    }

    @PutMapping("/rosters/{id}/lines")
    @RequiresPermission(AttendancePermissions.ROSTER_UPDATE)
    public RosterView lines(@PathVariable UUID id, @Valid @RequestBody LinesRequest req) {
        return rosters.putLines(id, new LinesInput(req.version(), req.lines(), req.remove(), req.overrideReason()));
    }

    @PostMapping("/rosters/{id}/validate")
    @RequiresPermission(AttendancePermissions.ROSTER_UPDATE)
    public ValidationView validate(@PathVariable UUID id) {
        return rosters.validate(id);
    }

    @PostMapping("/rosters/{id}/publish")
    @RequiresPermission(AttendancePermissions.ROSTER_PUBLISH)
    public RosterView publish(@PathVariable UUID id, @Valid @RequestBody PublishRequest req) {
        return rosters.publish(id, req.version(), req.overrideReason());
    }

    @PostMapping("/rosters/{id}/cancel")
    @RequiresPermission(AttendancePermissions.ROSTER_UPDATE)
    public RosterView cancel(@PathVariable UUID id, @Valid @RequestBody CancelRequest req) {
        return rosters.cancel(id, req.version(), req.reason());
    }
}
