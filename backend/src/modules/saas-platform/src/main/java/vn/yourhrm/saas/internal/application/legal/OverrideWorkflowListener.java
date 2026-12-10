package vn.yourhrm.saas.internal.application.legal;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.SaasProcessTypes;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Applies the outcome of {@code saas.LEGAL_PARAM_OVERRIDE} (US-SAAS-034) in a SaaS transaction and acknowledges the
 * callback; a failure (e.g. a FLOOR line the current pack no longer allows) is reported to Core for retry.
 */
@Component
class OverrideWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(OverrideWorkflowListener.class);

    private final OverrideSetService sets;
    private final WorkflowService workflow;

    OverrideWorkflowListener(OverrideSetService sets, WorkflowService workflow) {
        this.sets = sets;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!SaasProcessTypes.LEGAL_PARAM_OVERRIDE.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = sets.applyOutcome(e.subjectId(), e.outcome());
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to override set {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }
}
