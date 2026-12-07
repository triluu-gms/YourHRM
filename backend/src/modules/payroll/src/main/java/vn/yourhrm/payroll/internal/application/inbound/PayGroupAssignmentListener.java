package vn.yourhrm.payroll.internal.application.inbound;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupAssignmentService;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupAssignmentService.Outcome;
import vn.yourhrm.people.api.AssignmentEvents.AssignmentChanged;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.EmploymentChanged;
import vn.yourhrm.people.api.EmploymentEvents.HireCancelled;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated;
import vn.yourhrm.people.api.SeparationEvents.TerminationCancelled;

/**
 * Rule-based pay-group assignment from People's events (BR-PAY-085, US-PAY-021), a consumer of its own
 * ({@code pay.PayGroupAssignment}) so a failing assignment never blocks the projections of {@link PeopleListener}:
 * <ul>
 * <li>{@code EmployeeHired} (previews too: the onboarding readiness needs the pay group before the start): from the
 * hire date;</li>
 * <li>{@code AssignmentChanged} of the PRIMARY assignment (workplace, employee category) and
 * {@code EmploymentChanged} (employee category): from the version's start;</li>
 * <li>{@code EmployeeTerminated}: the rows end the day after the termination date (P8-03);
 * {@code HireCancelled}: the rows are cancelled (P8-02); {@code TerminationCancelled} with reinstatement: the last
 * row is open-ended again.</li>
 * </ul>
 */
@Component
class PayGroupAssignmentListener {

    static final String CONSUMER = "pay.PayGroupAssignment";

    private final Inbound inbound;
    private final PayGroupAssignmentService assignments;

    PayGroupAssignmentListener(Inbound inbound, PayGroupAssignmentService assignments) {
        this.inbound = inbound;
        this.assignments = assignments;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(EmployeeHired e) {
        receive(e, id -> assignments.onPlacement(e.employmentId(), e.legalEntityId(), e.hireDate(), e.hireDate(),
                e.workerCategoryCode(), e.employeeCategoryCode(), e.locationId()).outcome() == Outcome.ASSIGNED);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(AssignmentChanged e) {
        receive(e, id -> "PRIMARY".equals(e.assignmentType()) && e.validFrom() != null
                && assignments.onPlacement(e.employmentId(), e.legalEntityId(), null, e.validFrom(), null,
                        e.employeeCategoryCode(), e.locationId()).outcome() == Outcome.ASSIGNED);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(EmploymentChanged e) {
        receive(e, id -> e.validFrom() != null && assignments.onPlacement(e.employmentId(), e.legalEntityId(), null,
                e.validFrom(), null, e.employeeCategoryCode(), null).outcome() == Outcome.ASSIGNED);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(EmployeeTerminated e) {
        receive(e, id -> !assignments.onTerminated(e.employmentId(), e.legalEntityId(), e.terminationDate())
                .isEmpty());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(HireCancelled e) {
        receive(e, id -> !assignments.onHireCancelled(e.employmentId(), e.legalEntityId()).isEmpty());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(TerminationCancelled e) {
        receive(e, id -> e.employmentReinstated()
                && !assignments.onTerminationCancelled(e.employmentId(), e.legalEntityId()).isEmpty());
    }

    private void receive(PeopleEvent e, Inbound.Handler handler) {
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, handler);
    }
}
