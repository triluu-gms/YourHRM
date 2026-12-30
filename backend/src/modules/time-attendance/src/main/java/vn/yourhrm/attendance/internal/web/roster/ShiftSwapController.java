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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.roster.ShiftSwapService;
import vn.yourhrm.attendance.internal.application.roster.ShiftSwapService.Candidate;
import vn.yourhrm.attendance.internal.application.roster.ShiftSwapService.SwapInput;
import vn.yourhrm.attendance.internal.application.roster.ShiftSwapService.SwapView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Shift swaps between colleagues (BR-ATT-019): ESS requests and answers, the list for shift leads / HR. */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance")
class ShiftSwapController {

    private final ShiftSwapService swaps;

    ShiftSwapController(ShiftSwapService swaps) {
        this.swaps = swaps;
    }

    record SwapRequest(UUID employmentId, @NotNull LocalDate requesterDate, @NotNull UUID partnerEmploymentId,
            @NotNull LocalDate partnerDate, @NotBlank @Size(max = 1000) String reason) {
    }

    record AnswerRequest(@Size(max = 1000) String note) {
    }

    @GetMapping("/me/shift-swaps")
    @RequiresPermission(AttendancePermissions.SHIFT_SWAP_REQUEST)
    public List<SwapView> mine() {
        return swaps.mine();
    }

    @GetMapping("/me/shift-swaps/candidates")
    @RequiresPermission(AttendancePermissions.SHIFT_SWAP_REQUEST)
    public List<Candidate> candidates(@RequestParam(required = false) UUID employmentId,
            @RequestParam LocalDate date) {
        return swaps.candidates(employmentId, date);
    }

    @PostMapping("/me/shift-swaps")
    @RequiresPermission(AttendancePermissions.SHIFT_SWAP_REQUEST)
    public ResponseEntity<SwapView> request(@Valid @RequestBody SwapRequest req) {
        SwapView v = swaps.request(new SwapInput(req.employmentId(), req.requesterDate(), req.partnerEmploymentId(),
                req.partnerDate(), req.reason()));
        return ResponseEntity.created(URI.create("/api/v1/attendance/me/shift-swaps/" + v.id())).body(v);
    }

    @PostMapping("/me/shift-swaps/{id}/accept")
    @RequiresPermission(AttendancePermissions.SHIFT_SWAP_REQUEST)
    public SwapView accept(@PathVariable UUID id, @Valid @RequestBody(required = false) AnswerRequest req) {
        return swaps.accept(id, req == null ? null : req.note());
    }

    @PostMapping("/me/shift-swaps/{id}/decline")
    @RequiresPermission(AttendancePermissions.SHIFT_SWAP_REQUEST)
    public SwapView decline(@PathVariable UUID id, @Valid @RequestBody(required = false) AnswerRequest req) {
        return swaps.decline(id, req == null ? null : req.note());
    }

    @PostMapping("/me/shift-swaps/{id}/cancel")
    @RequiresPermission(AttendancePermissions.SHIFT_SWAP_REQUEST)
    public SwapView cancel(@PathVariable UUID id) {
        return swaps.cancel(id);
    }

    @GetMapping("/shift-swaps")
    @RequiresPermission(AttendancePermissions.SHIFT_SWAP_VIEW)
    public List<SwapView> list(@RequestParam(required = false) UUID orgUnitId,
            @RequestParam(required = false) String status, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        return swaps.list(orgUnitId, status, from, to);
    }
}
