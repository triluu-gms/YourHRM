package vn.yourhrm.core.internal.application;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Applies the outcome of {@code core.ROLE_GRANT} approvals (BR-CORE-036) and acknowledges the callback, like every
 * owner module does (Core never treats its own process type differently from the others').
 */
@Component
class RoleGrantWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(RoleGrantWorkflowListener.class);

    private final RoleGrantService grants;
    private final WorkflowService workflow;

    RoleGrantWorkflowListener(RoleGrantService grants, WorkflowService workflow) {
        this.grants = grants;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!AccessConfigCatalogues.PROCESS_ROLE_GRANT.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = grants.applyOutcome(e.subjectId(), e.outcome());
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to grant request {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }
}
