package vn.yourhrm.dev;

import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.AttendanceResults;
import vn.yourhrm.attendance.api.PayrollInbound;
import vn.yourhrm.attendance.api.PayrollInbound.PayCalendarPublished;
import vn.yourhrm.attendance.api.PayrollInbound.PayGroupAssigned;
import vn.yourhrm.attendance.api.PayrollInbound.PayrollRunStatusChanged;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * LOCAL DEVELOPMENT ONLY ({@code dev} profile): stand-in for the Payroll module, which does not exist yet. T&amp;A
 * creates its attendance periods from {@code pay.PayCalendarPublished} and attaches employments to them through
 * {@code pay.PayGroupAssigned}; both arrive through the in-process port {@link PayrollInbound}. These endpoints hand a
 * JSON payload to that port so the sample-data script ({@code scripts/sample-data/attendance.mjs}) can give the close
 * screens real periods. Each call is inbox-deduplicated by its {@code eventId}, exactly as a real event would be.
 */
@RestController
@Profile("dev")
@RequestMapping("/api/v1/dev/payroll")
public class DevPayrollController {

    private final PayrollInbound inbound;
    private final AttendanceResults results;

    public DevPayrollController(PayrollInbound inbound, AttendanceResults results) {
        this.inbound = inbound;
        this.results = results;
    }

    @PostMapping("/pay-calendars")
    @RequiresPermission(value = AttendancePermissions.PERIOD_CLOSE, tenantWide = true)
    public Map<String, String> payCalendar(@RequestBody PayCalendarPublished event) {
        return Map.of("outcome", inbound.deliver(event));
    }

    @PostMapping("/pay-group-assignments")
    @RequiresPermission(value = AttendancePermissions.PERIOD_CLOSE, tenantWide = true)
    public Map<String, String> payGroupAssigned(@RequestBody PayGroupAssigned event) {
        return Map.of("outcome", inbound.deliver(event));
    }

    /** Payroll's submit: holds the closed version for a run (ATT-P-17); {@code employmentId} null = PERIOD scope. */
    record AcquireHold(UUID periodId, int resultVersion, UUID payrollRunId, UUID employmentId) {
    }

    @PostMapping("/holds")
    @RequiresPermission(value = AttendancePermissions.PERIOD_CLOSE, tenantWide = true)
    public AttendanceResults.HoldOutcome acquireHold(@RequestBody AcquireHold r) {
        return results.acquireHold(r.periodId(), r.resultVersion(), r.payrollRunId(), r.employmentId());
    }

    @PostMapping("/run-status")
    @RequiresPermission(value = AttendancePermissions.PERIOD_CLOSE, tenantWide = true)
    public Map<String, String> runStatus(@RequestBody PayrollRunStatusChanged event) {
        return Map.of("outcome", inbound.deliver(event));
    }
}
