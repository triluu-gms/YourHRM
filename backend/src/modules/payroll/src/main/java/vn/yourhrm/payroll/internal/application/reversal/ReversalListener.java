package vn.yourhrm.payroll.internal.application.reversal;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Core's {@code WorkflowCompleted} of {@code pay.RUN_REVERSAL} (BR-PAY-079): applied in Payroll's transaction and
 * acknowledged; a failure is reported to Core for retry (the request stays PENDING).
 */
@Component
class ReversalListener {

    private static final Logger log = LoggerFactory.getLogger(ReversalListener.class);

    private final ReversalService reversals;
    private final ObjectProvider<WorkflowService> workflow;

    ReversalListener(ReversalService reversals, ObjectProvider<WorkflowService> workflow) {
        this.reversals = reversals;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!ReversalCatalogue.RUN_REVERSAL.equals(e.processTypeCode())) {
            return;
        }
        WorkflowService wf = workflow.getIfAvailable();
        Map<String, Object> result;
        try {
            result = reversals.outcome(e);
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to {} failed: {}", e.processTypeCode(), e.outcome(), e.subjectId(),
                    ex.getMessage());
            if (wf != null && e.callbackId() != null) {
                wf.reportCallbackFailure(e.callbackId(), String.valueOf(ex.getMessage()));
            }
            return;
        }
        if (wf != null && e.callbackId() != null) {
            wf.acknowledgeCallback(e.callbackId(), result);
        }
    }
}
