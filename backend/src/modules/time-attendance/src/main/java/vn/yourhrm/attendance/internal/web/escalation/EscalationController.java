package vn.yourhrm.attendance.internal.web.escalation;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.escalation.PendingEscalationService;
import vn.yourhrm.attendance.internal.application.escalation.PendingEscalationService.PeriodRun;
import vn.yourhrm.attendance.internal.infra.escalation.EscalationStore.Logged;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Escalation of requests pending before the close (BR-ATT-084): run by hand, and its log per period. */
@Entitled("module.att")
@RestController
@RequestMapping("/api/v1/attendance")
class EscalationController {

    private final PendingEscalationService escalations;

    EscalationController(PendingEscalationService escalations) {
        this.escalations = escalations;
    }

    record RunBody(UUID legalEntityId) {
    }

    @PostMapping("/escalations/run")
    @RequiresPermission(AttendancePermissions.ESCALATION_RUN)
    public List<PeriodRun> run(@RequestBody(required = false) RunBody body) {
        return escalations.runInScope(body == null ? null : body.legalEntityId());
    }

    @GetMapping("/attendance-periods/{periodId}/escalations")
    @RequiresPermission(AttendancePermissions.PERIOD_VIEW)
    public List<Logged> ofPeriod(@PathVariable UUID periodId) {
        return escalations.ofPeriod(periodId, null);
    }
}
