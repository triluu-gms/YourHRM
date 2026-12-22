package vn.yourhrm.recruitment.internal.plan;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.CoreEvents.OrgUnitChanged;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.HistoryEntry;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.StepCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Applies {@code rec.PLAN} approval outcomes (and returns to the requester) and flags plan lines on org units Core
 * closed or moved (BR-REC-006). Core has no position events yet, so {@code POSITION_RETIRED} is never set here.
 */
@Component
class PlanEventListener {

    private static final Logger log = LoggerFactory.getLogger(PlanEventListener.class);

    private final PlanService plans;
    private final WorkflowService workflow;

    PlanEventListener(PlanService plans, WorkflowService workflow) {
        this.plans = plans;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!PlanningCatalogues.PROCESS_PLAN.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = plans.applyOutcome(e.subjectId(), e.instanceId(), e.outcome(), decider(e.history()));
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to staffing plan {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }

    @EventListener
    void on(StepCompleted e) {
        if ("RETURNED".equals(e.outcome())) {
            plans.returned(e.instanceId());
        }
    }

    @EventListener
    void on(OrgUnitChanged e) {
        String flag = switch (e.change()) {
            case "CLOSED", "EFFECTIVE_CLOSED" -> "ORG_UNIT_RETIRED";
            case "MOVED", "EFFECTIVE_MOVED" -> "ORG_UNIT_MOVED";
            default -> null;
        };
        if (flag == null) {
            return;
        }
        Set<UUID> units = new HashSet<>(e.movedUnits());
        units.add(e.orgUnitId());
        try {
            int n = plans.flagOrgUnits(units, flag);
            if (n > 0) {
                log.info("{} staffing plan line(s) flagged {} after {} of org unit {}", n, flag, e.change(),
                        e.orgUnitId());
            }
        } catch (RuntimeException ex) {
            log.warn("Flagging plan lines after {} of org unit {} failed: {}", e.change(), e.orgUnitId(),
                    ex.getMessage());
        }
    }

    /** The user of the last decision in the trail. */
    static UUID decider(List<HistoryEntry> history) {
        UUID who = null;
        for (HistoryEntry h : history) {
            if (h.actorUserId() != null && !"SUBMIT".equals(h.action()) && !"COMMENT".equals(h.action())) {
                who = h.actorUserId();
            }
        }
        return who;
    }
}
