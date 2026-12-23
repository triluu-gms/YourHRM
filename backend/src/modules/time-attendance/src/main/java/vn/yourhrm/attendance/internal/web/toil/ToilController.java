package vn.yourhrm.attendance.internal.web.toil;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.ess.EssRequestService;
import vn.yourhrm.attendance.internal.application.toil.ToilService;
import vn.yourhrm.attendance.internal.application.toil.ToilService.AdjustInput;
import vn.yourhrm.attendance.internal.application.toil.ToilService.BalanceView;
import vn.yourhrm.attendance.internal.application.toil.ToilService.RunResult;
import vn.yourhrm.attendance.internal.infra.overtime.OvertimeStore.RequestRow;
import vn.yourhrm.attendance.internal.infra.toil.ToilStore.Txn;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Time off in lieu instead of overtime pay (BR-ATT-050, Dev3 ta-p2). */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance")
class ToilController {

    private final ToilService toil;
    private final EssRequestService ess;

    ToilController(ToilService toil, EssRequestService ess) {
        this.toil = toil;
        this.ess = ess;
    }

    record ChoiceBody(@NotNull String compChoice) {
    }

    record AdjustBody(int minutes, String reason, LocalDate lotWorkDate, String category) {
    }

    record SettleBody(@NotNull LocalDate lastWorkingDay) {
    }

    record RunBody(LocalDate asOf) {
    }

    /** PAY or TOIL for an overtime request before its approval (planner). */
    @PutMapping("/overtime-requests/{id}/comp-choice")
    @RequiresPermission(AttendancePermissions.OVERTIME_REQUEST)
    public RequestRow choose(@PathVariable UUID id, @Valid @RequestBody ChoiceBody b) {
        return toil.choose(id, b.compChoice());
    }

    /** PAY or TOIL for my own overtime request before its approval (ESS). */
    @PutMapping("/me/overtime-requests/{id}/comp-choice")
    @RequiresPermission(AttendancePermissions.OVERTIME_CONSENT)
    public RequestRow chooseMine(@PathVariable UUID id, @Valid @RequestBody ChoiceBody b) {
        return toil.choose(id, b.compChoice());
    }

    @GetMapping("/me/toil")
    @RequiresPermission(AttendancePermissions.ESS_VIEW)
    public BalanceView mine(@RequestParam(required = false) UUID employmentId,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate asOf) {
        return ess.myToil(toil, employmentId, asOf);
    }

    @GetMapping("/employments/{employmentId}/toil")
    @RequiresPermission(AttendancePermissions.TOIL_VIEW)
    public BalanceView balance(@PathVariable UUID employmentId,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate asOf) {
        return toil.balance(employmentId, asOf);
    }

    @GetMapping("/employments/{employmentId}/toil-ledger")
    @RequiresPermission(AttendancePermissions.TOIL_VIEW)
    public List<Txn> ledger(@PathVariable UUID employmentId) {
        return toil.ledger(employmentId);
    }

    @PostMapping("/employments/{employmentId}/toil-adjustments")
    @RequiresPermission(AttendancePermissions.TOIL_MANAGE)
    public BalanceView adjust(@PathVariable UUID employmentId, @RequestBody AdjustBody b) {
        return toil.adjust(employmentId, new AdjustInput(b.minutes(), b.reason(), b.lotWorkDate(), b.category()));
    }

    /** Pays out or forfeits the TOIL left of a leaver (the leaver early close does it by itself). */
    @PostMapping("/employments/{employmentId}/toil-settlement")
    @RequiresPermission(AttendancePermissions.TOIL_MANAGE)
    public BalanceView settle(@PathVariable UUID employmentId, @Valid @RequestBody SettleBody b) {
        return toil.settle(employmentId, b.lastWorkingDay());
    }

    /** The TOIL expiry run for the tenant (the nightly job runs it too). */
    @PostMapping("/toil/expiry")
    @RequiresPermission(value = AttendancePermissions.TOIL_MANAGE, tenantWide = true)
    public RunResult expire(@RequestBody(required = false) RunBody b) {
        return toil.expire(b == null || b.asOf() == null ? LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh"))
                : b.asOf());
    }
}
