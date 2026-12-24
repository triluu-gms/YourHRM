package vn.yourhrm.recruitment.internal.hire;

import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.people.api.ContractEvents.ProbationCompleted;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.HireCancelled;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated;
import vn.yourhrm.recruitment.internal.hire.HireInbox.Outcome;
import vn.yourhrm.shared.common.bus.ListenerBridge;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * People's published lifecycle events that close the hand-off loop (C12/C15, BR-REC-052/057), consumed in-process
 * after People's commit and, as safety net, from the bus ({@code PeopleHireBusBridge}) under the same inbox consumer
 * {@value #CONSUMER}: {@code people.HireCancelled} (no-show), {@code people.EmployeeHired} (final, the employee
 * started), {@code people.ProbationCompleted}, {@code people.EmployeeTerminated}. Events of employments that are not
 * a Recruitment hire are SKIPPED.
 */
@Component
class PeopleHireListener {

    static final String CONSUMER = "rec.PeopleHireStatus";
    private static final Logger log = LoggerFactory.getLogger(PeopleHireListener.class);

    private final HireInbox inbox;
    private final HandoffResults results;

    PeopleHireListener(HireInbox inbox, HandoffResults results) {
        this.inbox = inbox;
        this.results = results;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(HireCancelled e) {
        receive(e, () -> results.cancelled(e.employmentId(), e.cancelKind(), e.effectiveDate()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(EmployeeHired e) {
        if (!e.preview()) {
            receive(e, () -> results.started(e.employmentId(), e.hireDate()));
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(ProbationCompleted e) {
        receive(e, () -> results.probationCompleted(e.employmentId(), e.result(), e.resultDate()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(EmployeeTerminated e) {
        receive(e, () -> results.terminated(e.employmentId(), e.terminationDate()));
    }

    private void receive(PeopleEvent e, Supplier<Boolean> handler) {
        if (!TenantContext.isBound() || !TenantContext.current().tenantId().equals(e.tenantId())) {
            return;
        }
        try {
            Outcome outcome = inbox.receive(CONSUMER, inbox.contentId(e.eventType(), e), e.eventType(), handler);
            if (outcome == Outcome.FAILED && ListenerBridge.delivering()) {
                throw new IllegalStateException(e.eventType() + " failed in Recruitment (" + CONSUMER + ")");
            }
        } catch (RuntimeException ex) {
            if (ListenerBridge.delivering()) {
                throw ex;
            }
            log.warn("{} not recorded in the Recruitment inbox: {}", e.eventType(), ex.getClass().getSimpleName());
        }
    }
}
