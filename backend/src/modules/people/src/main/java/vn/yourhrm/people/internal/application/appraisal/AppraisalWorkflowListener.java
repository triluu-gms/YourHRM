package vn.yourhrm.people.internal.application.appraisal;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/** Applies the outcome of {@code hr.APPRAISAL_GOALS} approvals and acknowledges the callback. */
@Component
class AppraisalWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(AppraisalWorkflowListener.class);

    private final AppraisalService appraisals;
    private final WorkflowService workflow;

    AppraisalWorkflowListener(AppraisalService appraisals, WorkflowService workflow) {
        this.appraisals = appraisals;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!AppraisalCatalogues.PROCESS_GOALS.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = appraisals.applyGoalsOutcome(e.subjectId(), e.outcome());
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to appraisal {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }
}
