package vn.yourhrm.attendance.internal.web.trip;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.trip.TripService;
import vn.yourhrm.attendance.internal.application.trip.TripService.TripInput;
import vn.yourhrm.attendance.internal.infra.trip.TripStore.TripRow;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Business trips and work-from-home requests (BR-ATT-070): file (HR / manager on behalf, or the employee for their
 * own employment), withdraw while pending, cancel an approved one with a reason, list and read in scope.
 */
@Entitled(value = "module.att", legalEntityOf = "hr.employment", recordParam = "employmentId")
@RestController
@RequestMapping("/api/v1/attendance")
class TripController {

    private final TripService trips;

    TripController(TripService trips) {
        this.trips = trips;
    }

    record ReasonBody(String reason) {
    }

    @PostMapping("/employments/{employmentId}/trip-requests")
    @RequiresPermission(AttendancePermissions.TRIP_REQUEST)
    @ResponseStatus(HttpStatus.CREATED)
    public TripRow request(@PathVariable UUID employmentId, @RequestBody TripInput body) {
        return trips.request(employmentId, body);
    }

    @GetMapping("/employments/{employmentId}/trip-requests")
    @RequiresPermission(AttendancePermissions.TRIP_VIEW)
    public List<TripRow> ofEmployment(@PathVariable UUID employmentId,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return trips.ofEmployment(employmentId, from, to);
    }

    @GetMapping("/trip-requests")
    @RequiresPermission(AttendancePermissions.TRIP_VIEW)
    public List<TripRow> list(@RequestParam(required = false) String kind,
            @RequestParam(required = false) String status, @RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) UUID orgUnitId,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "200") int limit, @RequestParam(defaultValue = "0") int offset) {
        return trips.list(kind, status, legalEntityId, orgUnitId, from, to, limit, offset);
    }

    @GetMapping("/trip-requests/{id}")
    @RequiresPermission(AttendancePermissions.TRIP_VIEW)
    public TripRow get(@PathVariable UUID id) {
        return trips.get(id);
    }

    @PostMapping("/trip-requests/{id}/withdraw")
    @RequiresPermission(AttendancePermissions.TRIP_REQUEST)
    public TripRow withdraw(@PathVariable UUID id, @RequestBody(required = false) ReasonBody body) {
        return trips.withdraw(id, body == null ? null : body.reason());
    }

    @PostMapping("/trip-requests/{id}/cancel")
    @RequiresPermission(AttendancePermissions.TRIP_REQUEST)
    public TripRow cancel(@PathVariable UUID id, @RequestBody ReasonBody body) {
        return trips.cancel(id, body.reason());
    }
}
