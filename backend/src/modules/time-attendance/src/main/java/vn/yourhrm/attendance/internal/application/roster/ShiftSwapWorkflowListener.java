package vn.yourhrm.attendance.internal.application.roster;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.HistoryEntry;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/** Applies the shift lead's decision on a shift swap ({@code att.SHIFT_SWAP}, BR-ATT-019) and acknowledges Core. */
@Component
class ShiftSwapWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(ShiftSwapWorkflowListener.class);

    private final ShiftSwapService swaps;
    private final WorkflowService workflow;

    ShiftSwapWorkflowListener(ShiftSwapService swaps, WorkflowService workflow) {
        this.swaps = swaps;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!ShiftSwapCatalogue.PROCESS_SHIFT_SWAP.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = swaps.applyOutcome(e.subjectId(), e.outcome(), decider(e.history()));
        } catch (RuntimeException ex) {
            log.warn("Applying shift swap outcome {} to {} failed: {}", e.outcome(), e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }

    private static UUID decider(List<HistoryEntry> history) {
        UUID who = null;
        for (HistoryEntry h : history) {
            if (h.actorUserId() != null && !"SUBMIT".equals(h.action()) && !"COMMENT".equals(h.action())) {
                who = h.actorUserId();
            }
        }
        return who;
    }
}
