package vn.yourhrm.recruitment.internal.requisition;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.plan.PlanningCatalogues;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.StepCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/** Applies {@code rec.REQUISITION} outcomes and returns to the requester (GAP-063). */
@Component
class RequisitionWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(RequisitionWorkflowListener.class);

    private final RequisitionService requisitions;
    private final WorkflowService workflow;

    RequisitionWorkflowListener(RequisitionService requisitions, WorkflowService workflow) {
        this.requisitions = requisitions;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!PlanningCatalogues.PROCESS_REQUISITION.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = requisitions.applyOutcome(e.subjectId(), e.instanceId(), e.outcome());
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to requisition {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }

    @EventListener
    void on(StepCompleted e) {
        if ("RETURNED".equals(e.outcome())) {
            requisitions.returned(e.instanceId());
        }
    }
}
