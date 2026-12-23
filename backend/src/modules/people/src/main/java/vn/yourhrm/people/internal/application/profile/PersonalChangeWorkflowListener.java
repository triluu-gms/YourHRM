package vn.yourhrm.people.internal.application.profile;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Applies the outcome of {@code hr.PERSONAL_DATA_CHANGE} approvals (BR-PPL-022) and acknowledges the callback; a
 * failure is reported to Core for retry.
 */
@Component
class PersonalChangeWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(PersonalChangeWorkflowListener.class);

    private final PersonalChangeRequestService requests;
    private final WorkflowService workflow;

    PersonalChangeWorkflowListener(PersonalChangeRequestService requests, WorkflowService workflow) {
        this.requests = requests;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!ProfileKeys.PROCESS_PERSONAL_CHANGE.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = requests.applyOutcome(e);
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to change request {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }
}
