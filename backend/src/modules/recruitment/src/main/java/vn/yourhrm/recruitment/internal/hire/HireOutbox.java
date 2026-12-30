package vn.yourhrm.recruitment.internal.hire;

import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.api.HireEvent;
import vn.yourhrm.recruitment.internal.infra.RecOutbox;

/** The hiring events ({@link HireEvent} carries its own envelope fields) through the module's {@link RecOutbox}. */
@Component
public class HireOutbox {

    private final RecOutbox outbox;

    public HireOutbox(RecOutbox outbox) {
        this.outbox = outbox;
    }

    /** @return the event id (envelope {@code event_id}) */
    public UUID publish(HireEvent event) {
        return outbox.publish(event.tenantId(), event.eventType(), event.schemaVersion(), event.aggregateType(),
                event.aggregateId(), event.legalEntityId(), event.effectiveDate(), event);
    }
}
