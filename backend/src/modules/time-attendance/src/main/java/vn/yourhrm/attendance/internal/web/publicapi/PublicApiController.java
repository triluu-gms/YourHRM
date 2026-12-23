package vn.yourhrm.attendance.internal.web.publicapi;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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
import vn.yourhrm.attendance.internal.application.capture.PunchIntakeService.Receipt;
import vn.yourhrm.attendance.internal.application.publicapi.PublicApiService;
import vn.yourhrm.attendance.internal.application.publicapi.PublicApiService.BalanceV1;
import vn.yourhrm.attendance.internal.application.publicapi.PublicApiService.DayV1;
import vn.yourhrm.attendance.internal.application.publicapi.PublicApiService.PunchV1;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Public API v1 of T&amp;A (BR-ATT-085) under {@code /api/v1/attendance/public/v1}: push punches (idempotent by
 * {@code batchId}, per-punch dedup), read the daily timesheet and the leave balances of an employment. The contract
 * of these records is kept stable; internal views may change.
 */
@RestController
@Entitled("module.att")
@RequestMapping("/api/v1/attendance/public/v1")
class PublicApiController {

    private final PublicApiService api;

    PublicApiController(PublicApiService api) {
        this.api = api;
    }

    record PunchBatch(@Size(max = 128) String batchId, @NotNull @Size(max = 5000) List<@Valid PunchV1> punches) {
    }

    @PostMapping("/punches")
    @RequiresPermission(AttendancePermissions.DEVICE_INGEST)
    public Receipt push(@Valid @RequestBody PunchBatch b) {
        return api.pushPunches(b.batchId(), b.punches());
    }

    @GetMapping("/employments/{employmentId}/timesheet")
    @Entitled(value = "module.att", legalEntityOf = "hr.employment", recordParam = "employmentId")
    @RequiresPermission(AttendancePermissions.TIMESHEET_VIEW)
    public List<DayV1> timesheet(@PathVariable UUID employmentId,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to) {
        return api.timesheet(employmentId, from, to);
    }

    @GetMapping("/employments/{employmentId}/leave-balances")
    @Entitled(value = "module.att", legalEntityOf = "hr.employment", recordParam = "employmentId")
    @RequiresPermission(AttendancePermissions.LEAVE_BALANCE_VIEW)
    public List<BalanceV1> balances(@PathVariable UUID employmentId,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate asOf) {
        return api.leaveBalances(employmentId, asOf);
    }
}
