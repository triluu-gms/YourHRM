package vn.yourhrm.people.internal.application.documents;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/** Applies the outcome of {@code hr.LETTER_REQUEST} approvals (BR-PPL-132) and acknowledges the callback. */
@Component
class LetterWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(LetterWorkflowListener.class);

    private final LetterService letters;
    private final WorkflowService workflow;

    LetterWorkflowListener(LetterService letters, WorkflowService workflow) {
        this.letters = letters;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!DocumentKeys.PROCESS_LETTER.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = letters.applyOutcome(e);
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to letter request {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }
}
