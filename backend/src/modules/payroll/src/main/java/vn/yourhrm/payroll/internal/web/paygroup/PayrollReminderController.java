package vn.yourhrm.payroll.internal.web.paygroup;

import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.PayrollReminderJobs.Summary;
import vn.yourhrm.payroll.internal.application.paygroup.PayCalendarReminderService;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.time.BusinessClock;

/** Runs the daily pay calendar reminders by hand (US-PAY-019) until the platform job scheduler exists. */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/reminders")
class PayrollReminderController {

    private final PayCalendarReminderService reminders;
    private final BusinessClock clock;

    PayrollReminderController(PayCalendarReminderService reminders, BusinessClock clock) {
        this.reminders = reminders;
        this.clock = clock;
    }

    /** {@code date} defaults to today (Asia/Ho_Chi_Minh). */
    @PostMapping("/run")
    @RequiresPermission(PayrollPermissions.REMINDER_RUN)
    public Summary run(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return reminders.runInScope(date == null ? clock.today() : date);
    }
}
