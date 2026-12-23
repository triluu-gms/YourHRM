package vn.yourhrm.attendance.internal.web.leave;

import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.leave.LeaveCancellationService;
import vn.yourhrm.attendance.internal.application.leave.LeaveCancellationService.Outcome;
import vn.yourhrm.attendance.internal.infra.leave.LeaveCancellationStore.Cancellation;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Cancel or shorten an APPROVED leave (BR-ATT-066). The coarse gate is {@code att.leave_request.create}; the service
 * then decides: HR with {@code att.leave_request.manage} in scope at any time, the employee only before the start.
 */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance")
class LeaveCancellationController {

    private final LeaveCancellationService service;

    LeaveCancellationController(LeaveCancellationService service) {
        this.service = service;
    }

    record CancelBody(String reason) {
    }

    record ShortenBody(@NotNull LocalDate newEndDate, String newEndPart, String reason) {
    }

    @PostMapping("/leave-requests/{id}/cancel")
    @RequiresPermission(AttendancePermissions.LEAVE_REQUEST_CREATE)
    public Outcome cancel(@PathVariable UUID id, @RequestBody CancelBody body) {
        return service.cancel(id, body.reason());
    }

    @PostMapping("/leave-requests/{id}/shorten")
    @RequiresPermission(AttendancePermissions.LEAVE_REQUEST_CREATE)
    public Outcome shorten(@PathVariable UUID id, @RequestBody ShortenBody body) {
        return service.shorten(id, body.newEndDate(), body.newEndPart(), body.reason());
    }

    @GetMapping("/leave-requests/{id}/cancellations")
    @RequiresPermission(AttendancePermissions.LEAVE_REQUEST_VIEW)
    public List<Cancellation> history(@PathVariable UUID id) {
        return service.history(id);
    }
}
