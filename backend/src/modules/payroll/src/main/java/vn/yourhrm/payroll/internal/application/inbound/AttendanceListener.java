package vn.yourhrm.payroll.internal.application.inbound;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.attendance.api.AttendancePeriodClosed;
import vn.yourhrm.attendance.api.AttendancePeriodLocked;
import vn.yourhrm.attendance.api.AttendancePeriodReopened;
import vn.yourhrm.attendance.api.AttendanceResults;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.AttResult;

/**
 * Payroll's pointer to the Attendance Result versions T&amp;A publishes (US-PAY-023, IF-PAY-C-19..27,
 * {@code pay.ext_att_result}): {@code att.AttendancePeriodClosed} adds the version and makes it current for its period
 * and scope, {@code AttendancePeriodReopened} withdraws the current versions, {@code AttendancePeriodLocked} marks the
 * one a payroll run consumed. Payroll never reads {@code att} tables: the result header comes from
 * {@link AttendanceResults}, the lines are pulled through it when an employee is calculated.
 */
@Component
class AttendanceListener {

    static final String CONSUMER = "pay.AttendanceResultProjection";

    private final Inbound inbound;
    private final ProjectionStore store;
    private final AttendanceResults results;

    AttendanceListener(Inbound inbound, ProjectionStore store, AttendanceResults results) {
        this.inbound = inbound;
        this.store = store;
        this.results = results;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(AttendancePeriodClosed e) {
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, id -> {
            String kind = results.result(e.resultId()).map(AttendanceResults.Result::kind)
                    .orElse("PERIOD".equals(e.scope()) ? "REGULAR" : "EARLY_CLOSE");
            store.publishAttResult(new AttResult(e.periodId(), e.resultId(), e.resultVersion(), e.scope(), kind,
                    "PERIOD".equals(e.scope()) ? null : e.employmentId(), e.legalEntityId(), e.payGroupId(),
                    e.periodStart(), e.periodEnd(), e.checksum(), "PUBLISHED", "CLOSED", true), id);
            return true;
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(AttendancePeriodReopened e) {
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, id -> store.withdrawAttResults(e.periodId()) > 0);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(AttendancePeriodLocked e) {
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, id -> store.lockAttResult(e.resultId()) > 0);
    }
}
