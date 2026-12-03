package vn.yourhrm.payroll.internal.application.run;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.attendance.api.AttendancePeriodClosed;
import vn.yourhrm.attendance.api.AttendancePeriodHoldReleased;
import vn.yourhrm.attendance.api.AttendancePeriodLocked;
import vn.yourhrm.attendance.api.AttendancePeriodReopened;
import vn.yourhrm.payroll.internal.application.PayrollProcessTypes;
import vn.yourhrm.payroll.internal.application.inbound.Inbound;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * What payroll runs hear from other modules:
 * <ul>
 *   <li>Core's {@code WorkflowCompleted} of {@code pay.RUN_APPROVAL} / {@code pay.RUN_UNLOCK}: applied in Payroll's
 *       transaction and acknowledged; a failure is reported to Core for retry (the run stays SUBMITTED).</li>
 *   <li>T&amp;A's {@code AttendancePeriodLocked} (the mirror becomes CONSUMED), {@code AttendancePeriodHoldReleased}
 *       (mirrored RELEASED), {@code AttendancePeriodReopened} and a new {@code AttendancePeriodClosed} version (runs
 *       not yet submitted that use the period become stale, gap §7.2).</li>
 * </ul>
 */
@Component
class RunListeners {

    static final String CONSUMER = "pay.RunAttendance";
    private static final Logger log = LoggerFactory.getLogger(RunListeners.class);
    private static final Set<String> RELEASE_REASONS = Set.of("REJECTED", "WITHDRAWN", "CANCELLED",
            "REOPEN_REQUESTED", "UNLOCKED");

    private final RunApprovalService approvals;
    private final ObjectProvider<WorkflowService> workflow;
    private final Inbound inbound;
    private final RunStore store;

    RunListeners(RunApprovalService approvals, ObjectProvider<WorkflowService> workflow, Inbound inbound,
            RunStore store) {
        this.approvals = approvals;
        this.workflow = workflow;
        this.inbound = inbound;
        this.store = store;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        boolean run = PayrollProcessTypes.RUN_APPROVAL.equals(e.processTypeCode());
        boolean unlock = PayrollProcessTypes.RUN_UNLOCK.equals(e.processTypeCode());
        if (!run && !unlock) {
            return;
        }
        WorkflowService wf = workflow.getIfAvailable();
        Map<String, Object> result;
        try {
            result = run ? approvals.runOutcome(e) : approvals.unlockOutcome(e);
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to {} failed: {}", e.processTypeCode(), e.outcome(), e.subjectId(),
                    ex.getMessage());
            if (wf != null && e.callbackId() != null) {
                wf.reportCallbackFailure(e.callbackId(), String.valueOf(ex.getMessage()));
            }
            return;
        }
        if (wf != null && e.callbackId() != null) {
            wf.acknowledgeCallback(e.callbackId(), result);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(AttendancePeriodLocked e) {
        if (e.payrollRunId() == null) {
            return;
        }
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e,
                id -> store.holdConsumed(e.payrollRunId(), e.resultId()) > 0);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(AttendancePeriodHoldReleased e) {
        if (e.payrollRunId() == null || !RELEASE_REASONS.contains(e.reason())) {
            return;
        }
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e,
                id -> store.holdsReleased(e.payrollRunId(), e.resultId(), e.reason()) > 0);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(AttendancePeriodReopened e) {
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, id -> stale(
                store.openRunsUsingPeriod(e.periodId(), null, null, null), "ATTENDANCE_REOPENED"));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(AttendancePeriodClosed e) {
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, id -> stale(
                store.openRunsUsingPeriod(e.periodId(), e.scope(), "PERIOD".equals(e.scope()) ? null
                        : e.employmentId(), e.resultVersion()), "ATTENDANCE_NEW_VERSION"));
    }

    private boolean stale(java.util.List<UUID> runs, String reason) {
        runs.forEach(r -> store.markStale(r, reason));
        return !runs.isEmpty();
    }
}
