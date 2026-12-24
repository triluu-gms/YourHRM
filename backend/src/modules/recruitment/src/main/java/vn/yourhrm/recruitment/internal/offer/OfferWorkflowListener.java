package vn.yourhrm.recruitment.internal.offer;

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

/** Applies the decision of the {@code rec.OFFER} approval to the offer and acknowledges the callback (T&amp;A pattern). */
@Component
class OfferWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(OfferWorkflowListener.class);

    private final OfferService offers;
    private final WorkflowService workflow;

    OfferWorkflowListener(OfferService offers, WorkflowService workflow) {
        this.offers = offers;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!OfferCatalogues.PROCESS_OFFER.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = offers.applyOutcome(e.subjectId(), e.outcome(), decider(e.history()));
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to offer {} failed: {}", e.processTypeCode(), e.outcome(),
                    e.subjectId(), ex.getMessage());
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
