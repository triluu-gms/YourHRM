package vn.yourhrm.payroll.internal.web.paygroup;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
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
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.paygroup.PayCalendarService;
import vn.yourhrm.payroll.internal.application.paygroup.PayCalendarService.CalendarView;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupService;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupService.MethodChangeResult;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupService.PayGroupView;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupService.SaveResult;
import vn.yourhrm.payroll.internal.domain.paygroup.PayGroupSpec;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Pay groups and pay calendars (BRD 04 §4.1: BR-PAY-008/009; US-PAY-018/019/020; IF-PAY-P-05). Dates are ISO
 * {@code yyyy-MM-dd}; period ends are inclusive. Publishing a calendar emits {@code pay.PayCalendarPublished}, which
 * opens the attendance periods in T&amp;A with the standard-day method.
 */
@Entitled(value = "module.pay", legalEntityOf = "pay.pay-group")
@RestController
@RequestMapping("/api/v1/payroll/pay-groups")
class PayGroupController {

    private final PayGroupService groups;
    private final PayCalendarService calendars;
    private final EntitlementCheck entitlement;

    PayGroupController(PayGroupService groups, PayCalendarService calendars, EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.groups = groups;
        this.calendars = calendars;
    }

    /** A pay group as entered; omitted values take the defaults (monthly, start day 1, offsets 2 / 5, FIXED_DAYS). */
    record PayGroupRequest(@Size(max = 40) String code, @Size(max = 200) String nameVi, @Size(max = 200) String nameEn,
            UUID legalEntityId, String frequency, Integer periodStartDay, Integer attendanceCutoffDay,
            Integer otCutoffDay, Integer payDay, Integer payDayMonthOffset, Integer attCloseOffsetWd,
            Integer approvalOffsetWd, String stdDayMethod, BigDecimal stdDayValue, UUID payerBankAccountId,
            @Size(max = 80) String approvalFlowCode, @Size(max = 80) String payslipTemplateCode, Boolean confidential,
            String status, Integer version) {

        PayGroupSpec.Input toInput() {
            return new PayGroupSpec.Input(code, nameVi, nameEn, legalEntityId, frequency, periodStartDay,
                    attendanceCutoffDay, otCutoffDay, payDay, payDayMonthOffset, attCloseOffsetWd, approvalOffsetWd,
                    stdDayMethod, stdDayValue, payerBankAccountId, approvalFlowCode, payslipTemplateCode,
                    confidential);
        }
    }

    /** US-PAY-020: the method and value apply from {@code effectiveFrom} (a period start, typically). */
    record MethodChangeRequest(@NotNull String stdDayMethod, BigDecimal stdDayValue, @NotNull LocalDate effectiveFrom,
            Integer version) {
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.PAYGROUP_VIEW)
    public List<PayGroupView> list(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) String status) {
        return groups.list(legalEntityId, status);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.PAYGROUP_VIEW)
    public PayGroupView get(@PathVariable UUID id) {
        return groups.get(id);
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.PAYGROUP_UPDATE)
    public ResponseEntity<PayGroupView> create(@Valid @RequestBody PayGroupRequest req) {
        entitlement.requireChange("module.pay", req.legalEntityId());
        PayGroupView v = groups.create(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/pay-groups/" + v.id())).body(v);
    }

    /** Replaces every setting but the code; republishes the open periods of published calendars when they change. */
    @PutMapping("/{id}")
    @RequiresPermission(PayrollPermissions.PAYGROUP_UPDATE)
    public SaveResult update(@PathVariable UUID id, @Valid @RequestBody PayGroupRequest req) {
        entitlement.requireChange("module.pay", req.legalEntityId());
        return groups.update(id, req.toInput(), req.status(), req.version());
    }

    @PostMapping("/{id}/std-day-method")
    @RequiresPermission(PayrollPermissions.PAYGROUP_UPDATE)
    public MethodChangeResult changeStdDayMethod(@PathVariable UUID id,
            @Valid @RequestBody MethodChangeRequest req) {
        return groups.changeStdDayMethod(id, req.stdDayMethod(), req.stdDayValue(), req.effectiveFrom(),
                req.version());
    }

    // ------------------------------------------------------------------------------------------- calendars

    @GetMapping("/{id}/calendars")
    @RequiresPermission(PayrollPermissions.PAYGROUP_VIEW)
    public List<CalendarView> calendars(@PathVariable UUID id) {
        return calendars.calendars(id);
    }

    @GetMapping("/{id}/calendars/{year}")
    @RequiresPermission(PayrollPermissions.PAYGROUP_VIEW)
    public CalendarView calendar(@PathVariable UUID id, @PathVariable int year) {
        return calendars.calendar(id, year);
    }

    /** Creates or regenerates the DRAFT calendar of the year (12 periods). */
    @PostMapping("/{id}/calendars/{year}/generate")
    @RequiresPermission(PayrollPermissions.CALENDAR_PUBLISH)
    public CalendarView generate(@PathVariable UUID id, @PathVariable int year) {
        return calendars.generate(id, year);
    }

    @PostMapping("/{id}/calendars/{year}/publish")
    @RequiresPermission(PayrollPermissions.CALENDAR_PUBLISH)
    public CalendarView publish(@PathVariable UUID id, @PathVariable int year) {
        return calendars.publish(id, year);
    }
}
