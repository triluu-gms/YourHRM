package vn.yourhrm.core.internal.application;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Applies the outcome of {@code core.REORG} to the reorg package (P-02 step 4) and acknowledges the callback; a
 * failure is reported to the workflow console for retry (NFR-CORE-004), like the owner modules do.
 */
@Component
class ReorgWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(ReorgWorkflowListener.class);

    private final ReorgService reorgs;
    private final WorkflowService workflow;

    ReorgWorkflowListener(ReorgService reorgs, WorkflowService workflow) {
        this.reorgs = reorgs;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!PositionCatalogues.PROCESS_REORG.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = reorgs.applyOutcome(e.subjectId(), e.outcome());
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to reorg package {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }
}
