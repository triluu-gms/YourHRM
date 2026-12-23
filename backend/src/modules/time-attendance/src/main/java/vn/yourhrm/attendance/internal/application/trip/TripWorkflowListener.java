package vn.yourhrm.attendance.internal.application.trip;

import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.HistoryEntry;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/** Applies the outcome of a trip / WFH approval ({@code att.BUSINESS_TRIP}, {@code att.WFH}) and acknowledges it. */
@Component
class TripWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(TripWorkflowListener.class);

    private final TripService trips;
    private final WorkflowService workflow;

    TripWorkflowListener(TripService trips, WorkflowService workflow) {
        this.trips = trips;
        this.workflow = workflow;
    }

    @EventListener
    void onWorkflow(WorkflowCompleted e) {
        if (!TripCatalogues.PROCESS_TRIP.equals(e.processTypeCode())
                && !TripCatalogues.PROCESS_WFH.equals(e.processTypeCode())) {
            return;
        }
        UUID decider = e.history().stream().filter(h -> h.stepNo() != null).reduce((a, b) -> b)
                .map(HistoryEntry::actorUserId).orElse(null);
        try {
            Map<String, Object> result = trips.applyOutcome(e.subjectId(), e.outcome(), decider);
            workflow.acknowledgeCallback(e.callbackId(), result);
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to request {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
        }
    }
}
