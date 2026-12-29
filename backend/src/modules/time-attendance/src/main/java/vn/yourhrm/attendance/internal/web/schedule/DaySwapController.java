package vn.yourhrm.attendance.internal.web.schedule;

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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.schedule.DaySwapService;
import vn.yourhrm.attendance.internal.application.schedule.DaySwapService.SwapInput;
import vn.yourhrm.attendance.internal.application.schedule.DaySwapService.SwapView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Day swaps with a make-up working day per legal entity (BRD 03 §4.1, BR-ATT-004). */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance")
class DaySwapController {

    private final DaySwapService swaps;

    DaySwapController(DaySwapService swaps) {
        this.swaps = swaps;
    }

    record SwapRequest(@NotNull UUID legalEntityId, UUID locationId, @Size(max = 40) String employeeCategoryCode,
            @NotNull LocalDate offDate, @NotNull LocalDate workDate, @NotBlank @Size(max = 200) String nameVi,
            @Size(max = 200) String nameEn, @NotBlank @Size(max = 1000) String reasonText,
            @Size(max = 200) String legalRef) {
    }

    record CancelRequest(@NotBlank @Size(max = 1000) String reason, @NotNull Integer version) {
    }

    @GetMapping("/day-swaps")
    @RequiresPermission(AttendancePermissions.DAY_SWAP_VIEW)
    public List<SwapView> list(@RequestParam UUID legalEntityId, @RequestParam LocalDate from,
            @RequestParam LocalDate to, @RequestParam(defaultValue = "false") boolean includeCancelled) {
        return swaps.list(legalEntityId, from, to, includeCancelled);
    }

    @PostMapping("/day-swaps")
    @RequiresPermission(AttendancePermissions.DAY_SWAP_UPDATE)
    public ResponseEntity<SwapView> create(@Valid @RequestBody SwapRequest req) {
        SwapView v = swaps.create(new SwapInput(req.legalEntityId(), req.locationId(), req.employeeCategoryCode(),
                req.offDate(), req.workDate(), req.nameVi(), req.nameEn(), req.reasonText(), req.legalRef()));
        return ResponseEntity.created(URI.create("/api/v1/attendance/day-swaps/" + v.id())).body(v);
    }

    @PostMapping("/day-swaps/{id}/cancel")
    @RequiresPermission(AttendancePermissions.DAY_SWAP_UPDATE)
    public SwapView cancel(@PathVariable UUID id, @Valid @RequestBody CancelRequest req) {
        return swaps.cancel(id, req.reason(), req.version());
    }
}
