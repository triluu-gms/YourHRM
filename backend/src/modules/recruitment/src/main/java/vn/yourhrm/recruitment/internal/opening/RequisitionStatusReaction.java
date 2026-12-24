package vn.yourhrm.recruitment.internal.opening;

import java.util.Set;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.api.RequisitionStatusChanged;
import vn.yourhrm.recruitment.internal.opening.OpeningStore.OpeningRow;

/**
 * BR-REC-019: the openings and postings follow their requisition. Runs synchronously inside the requisition's own
 * Recruitment transaction (the planning outbox publishes in-process), so the requisition change and its effect on the
 * openings commit together. On hold: OPEN openings go ON_HOLD and their postings come down; resumed: back to OPEN
 * (postings are re-published by the recruiter); closed / cancelled / filled: the openings end the same way and every
 * live posting comes down; re-opened after a fill: FILLED openings are OPEN again.
 */
@Component
class RequisitionStatusReaction {

    private static final Set<String> ACTIVE = Set.of("DRAFT", "OPEN", "ON_HOLD");

    private final OpeningStore store;
    private final PostingService postings;

    RequisitionStatusReaction(OpeningStore store, PostingService postings) {
        this.store = store;
        this.postings = postings;
    }

    @EventListener
    void on(RequisitionStatusChanged e) {
        for (OpeningRow o : store.openingsOf(e.requisitionId())) {
            switch (e.change()) {
                case "ON_HOLD" -> {
                    if ("OPEN".equals(o.status())) {
                        store.setOpeningStatus(o.id(), "ON_HOLD");
                    }
                    postings.takeDown(o.id(), "Requisition on hold");
                }
                case "RESUMED" -> {
                    if ("ON_HOLD".equals(o.status())) {
                        store.setOpeningStatus(o.id(), "OPEN");
                    }
                }
                case "CLOSED", "CANCELLED", "FILLED" -> {
                    if (ACTIVE.contains(o.status())) {
                        store.setOpeningStatus(o.id(), e.change());
                    }
                    postings.takeDown(o.id(), "Requisition " + e.change().toLowerCase(java.util.Locale.ROOT));
                }
                case "REOPENED" -> {
                    if ("FILLED".equals(o.status())) {
                        store.setOpeningStatus(o.id(), "OPEN");
                    }
                }
                default -> {
                    // APPROVED and anything newer: nothing to do for openings
                }
            }
        }
    }
}
