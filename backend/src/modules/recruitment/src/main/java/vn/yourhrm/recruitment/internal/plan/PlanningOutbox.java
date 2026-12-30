package vn.yourhrm.recruitment.internal.plan;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.infra.RecOutbox;

/** The planning and requisition events (schema version 1) through the module's {@link RecOutbox}. */
@Component
public class PlanningOutbox {

    private final RecOutbox outbox;

    public PlanningOutbox(RecOutbox outbox) {
        this.outbox = outbox;
    }

    /** @return the event id ({@code event_id} of the envelope) */
    public UUID publish(String eventType, String aggregateType, UUID aggregateId, UUID legalEntityId,
            LocalDate effectiveDate, Object event) {
        return outbox.publish(null, eventType, 1, aggregateType, aggregateId, legalEntityId, effectiveDate, event);
    }
}
