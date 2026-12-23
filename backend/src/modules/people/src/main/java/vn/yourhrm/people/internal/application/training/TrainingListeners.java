package vn.yourhrm.people.internal.application.training;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.SeparationEvents.TerminationCancelled;
import vn.yourhrm.people.api.SeparationEvents.TerminationScheduled;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Training reactions: self-enrolment approvals ({@code hr.TRAINING_ENROLMENT}) and the separation stream (training
 * refund on early leave, BR-PPL-101). The People events are handled in the transaction that publishes them, so the
 * refund commits with the scheduled termination (NFR-PPL-002).
 */
@Component
class TrainingListeners {

    private static final Logger log = LoggerFactory.getLogger(TrainingListeners.class);

    private final TrainingService training;
    private final TrainingBondService bonds;
    private final WorkflowService workflow;

    TrainingListeners(TrainingService training, TrainingBondService bonds, WorkflowService workflow) {
        this.training = training;
        this.bonds = bonds;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!TrainingCatalogues.PROCESS_ENROLMENT.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = training.applyEnrolmentOutcome(e.subjectId(), e.outcome());
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to enrolment {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }

    @EventListener
    @HrTransactional
    void on(TerminationScheduled e) {
        bonds.onTerminationScheduled(e.employmentId(), e.separationId(), e.terminationDate(), e.initiatedBy(),
                e.separationType());
    }

    @EventListener
    @HrTransactional
    void on(TerminationCancelled e) {
        bonds.onTerminationCancelled(e.separationId());
    }
}
