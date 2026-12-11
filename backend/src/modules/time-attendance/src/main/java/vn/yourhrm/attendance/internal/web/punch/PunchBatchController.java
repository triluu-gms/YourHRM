package vn.yourhrm.attendance.internal.web.punch;

import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.punch.PunchBatchService;
import vn.yourhrm.attendance.internal.application.punch.PunchBatchService.BatchView;
import vn.yourhrm.attendance.internal.application.punch.PunchBatchService.VoidResult;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Punch import batches (one per Core import job of an {@code ATT_PUNCH_*} type) and their void (BR-ATT-025,
 * US-ATT-020, Q13). The void never changes a raw punch; see {@link PunchBatchService}.
 */
@RestController
@Entitled("module.att")
@RequestMapping("/api/v1/attendance")
class PunchBatchController {

    private final PunchBatchService batches;

    PunchBatchController(PunchBatchService batches) {
        this.batches = batches;
    }

    record VoidRequest(String reason) {
    }

    /** Batches with punches dated in {@code [from, to]} (at most 92 days), newest first. */
    @GetMapping("/punch-imports")
    @RequiresPermission(AttendancePermissions.PUNCH_VIEW)
    public List<BatchView> list(@RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to,
            @RequestParam(required = false) UUID importJobId, @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return batches.list(from, to, importJobId, limit, offset);
    }

    @GetMapping("/punch-imports/{importJobId}")
    @RequiresPermission(AttendancePermissions.PUNCH_VIEW)
    public BatchView get(@PathVariable UUID importJobId) {
        return batches.get(importJobId);
    }

    @PostMapping("/punch-imports/{importJobId}/void")
    @RequiresPermission(AttendancePermissions.PUNCH_VOID)
    public VoidResult voidBatch(@PathVariable UUID importJobId, @Valid @RequestBody VoidRequest req) {
        return batches.voidBatch(importJobId, req.reason());
    }
}
