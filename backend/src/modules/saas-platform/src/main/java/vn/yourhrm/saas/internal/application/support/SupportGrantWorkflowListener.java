package vn.yourhrm.saas.internal.application.support;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.SaasProcessTypes;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/** Applies the tenant's decision on {@code saas.SUPPORT_GRANT} (US-SAAS-016) and acknowledges the callback. */
@Component
class SupportGrantWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(SupportGrantWorkflowListener.class);

    private final SupportGrantService grants;
    private final WorkflowService workflow;

    SupportGrantWorkflowListener(SupportGrantService grants, WorkflowService workflow) {
        this.grants = grants;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!SaasProcessTypes.SUPPORT_GRANT.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = grants.applyOutcome(e.subjectId(), e.outcome(), e.history());
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to support grant {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }
}
