package vn.yourhrm.attendance.internal.application.toil;

import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.attendance.internal.infra.AttInbox.Outcome;
import vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated;
import vn.yourhrm.shared.common.bus.ListenerBridge;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Settles the TOIL left of a leaver when People reports the termination (D-ta-dev3-11, BR-ATT-050, Dev3 ta-p2-r2):
 * {@code people.EmployeeTerminated} after People's commit, through T&amp;A's inbox under its own consumer
 * {@value #CONSUMER} (dedupe, FAILED dead letter at {@code GET /api/v1/attendance/integration/inbox}), so it neither
 * depends on nor disturbs the employment projection. The settlement is dated on the last working day (else the
 * termination date) and is idempotent; see {@link ToilService#autoSettleTermination}.
 */
@Component
class ToilTerminationListener {

    static final String CONSUMER = "att.ToilTermination";

    private static final Logger log = LoggerFactory.getLogger(ToilTerminationListener.class);

    private final ToilTerminationInbound inbound;

    ToilTerminationListener(ToilTerminationInbound inbound) {
        this.inbound = inbound;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(EmployeeTerminated e) {
        if (!TenantContext.isBound() || !TenantContext.current().tenantId().equals(e.tenantId())) {
            return;
        }
        try {
            if (inbound.receive(e) == Outcome.FAILED) {
                if (ListenerBridge.delivering()) {
                    throw new IllegalStateException(e.eventType() + " failed in T&A (" + CONSUMER + ")");
                }
                log.warn("{} failed in T&A ({}) and is kept as a dead letter", e.eventType(), CONSUMER);
            }
        } catch (RuntimeException ex) {
            if (ListenerBridge.delivering()) {
                throw ex;                       // the bus copy: let the bus retry it
            }
            log.warn("{} not recorded in the T&A inbox ({}): {}", e.eventType(), CONSUMER,
                    ex.getClass().getSimpleName());
        }
    }

    static LocalDate lastWorkingDay(EmployeeTerminated e) {
        if (e.lastWorkingDate() != null) {
            return e.lastWorkingDate();
        }
        return e.terminationDate() != null ? e.terminationDate() : e.effectiveDate();
    }
}
