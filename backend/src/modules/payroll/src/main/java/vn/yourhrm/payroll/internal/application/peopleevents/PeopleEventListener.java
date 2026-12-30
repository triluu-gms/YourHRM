package vn.yourhrm.payroll.internal.application.peopleevents;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.payroll.internal.application.inbound.Inbound;
import vn.yourhrm.people.api.AdvanceDeductionRequested;
import vn.yourhrm.people.api.AppraisalFinalised;
import vn.yourhrm.people.api.ExpenseReimbursementApproved;
import vn.yourhrm.people.api.MaterialLiabilityDecided;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.people.api.RewardApproved;
import vn.yourhrm.people.api.SecondmentChanged;
import vn.yourhrm.people.api.TrainingRefundCancelled;
import vn.yourhrm.people.api.TrainingRefundRequested;

/**
 * Payroll's consumer of the People P2 events with a pay effect (BR-PAY-086 P2, BR-PAY-094; IF-PAY-C-17/39/40), after
 * People's commit, through Payroll's inbox (consumer {@value #CONSUMER}) and the event bus safety net. The handler is
 * {@link PeopleEventIntakeService}; initial-load events (opening balance import) have no pay effect and are skipped.
 */
@Component
class PeopleEventListener {

    static final String CONSUMER = "pay.PeopleEventIntake";

    private final Inbound inbound;
    private final PeopleEventIntakeService intake;

    PeopleEventListener(Inbound inbound, PeopleEventIntakeService intake) {
        this.inbound = inbound;
        this.intake = intake;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(RewardApproved e) {
        receive(e, id -> intake.onReward(e, id));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(ExpenseReimbursementApproved e) {
        receive(e, id -> intake.onExpense(e, id));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(AppraisalFinalised e) {
        receive(e, id -> intake.onAppraisal(e, id));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(AdvanceDeductionRequested e) {
        receive(e, id -> intake.onAdvanceDeduction(e, id));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(TrainingRefundRequested e) {
        receive(e, id -> intake.onTrainingRefund(e, id));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(TrainingRefundCancelled e) {
        receive(e, id -> intake.onTrainingRefundCancelled(e, id));
    }

    /** PAY-P2C-09 (BR-PPL-083): a decided / cancelled material liability, a DAMAGE_COMPENSATION order. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(MaterialLiabilityDecided e) {
        receive(e, id -> intake.onMaterialLiability(e, id));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(SecondmentChanged e) {
        receive(e, id -> intake.onSecondment(SecondmentChange.of(e), id));
    }

    private void receive(PeopleEvent e, Inbound.Handler handler) {
        if (e.initialLoad()) {
            return;
        }
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, handler);
    }
}
