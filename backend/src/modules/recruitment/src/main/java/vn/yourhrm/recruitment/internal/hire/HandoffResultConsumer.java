package vn.yourhrm.recruitment.internal.hire;

import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.recruitment.internal.hire.HireInbox.Outcome;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.bus.ListenerBridge;

/**
 * Bus consumer {@value #NAME} of People's hand-off answers, by CONTRACT (GAP-019: People does not publish them yet,
 * so the payload is defined here and parsed into Recruitment's own reading, never People's classes):
 * <pre>
 * people.HireHandoffProcessed v1 {hireId, status: ACCEPTED | REJECTED, personId, employmentId, assignmentId,
 *                                 contractId, reasonCode, reason}
 * people.StartDateChanged     v1 {hireId (optional), employmentId, newStartDate, previousStartDate}
 * </pre>
 * Deduped in {@code rec.inbox_message} on the envelope event id; a failed handler throws so the bus retries.
 */
@Component
class HandoffResultConsumer implements BusConsumer {

    static final String NAME = "rec.HireHandoffResults";
    static final String PROCESSED = "people.HireHandoffProcessed";
    static final String START_DATE_CHANGED = "people.StartDateChanged";

    private final HireInbox inbox;
    private final HandoffResults results;
    private final JsonMapper json;

    HandoffResultConsumer(HireInbox inbox, HandoffResults results, JsonMapper json) {
        this.inbox = inbox;
        this.results = results;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(PROCESSED, START_DATE_CHANGED);
    }

    @Override
    public void handle(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        Outcome outcome = inbox.receive(NAME, event.eventId(), event.eventType(), () -> switch (event.eventType()) {
            case PROCESSED -> "ACCEPTED".equals(text(p, "status"))
                    ? results.accepted(uuid(p, "hireId"), uuid(p, "personId"), uuid(p, "employmentId"),
                            uuid(p, "assignmentId"), uuid(p, "contractId"))
                    : results.rejected(uuid(p, "hireId"), text(p, "reasonCode"), text(p, "reason"));
            case START_DATE_CHANGED -> results.startDateChanged(uuid(p, "hireId"), uuid(p, "employmentId"),
                    text(p, "newStartDate") == null ? null : LocalDate.parse(text(p, "newStartDate")));
            default -> false;
        });
        if (outcome == Outcome.FAILED) {
            throw new IllegalStateException(event.eventType() + " failed in Recruitment (" + NAME + ")");
        }
    }

    private static String text(JsonNode p, String field) {
        JsonNode n = p.get(field);
        return n == null || n.isNull() ? null : n.asString();
    }

    private static UUID uuid(JsonNode p, String field) {
        String s = text(p, field);
        return s == null ? null : UUID.fromString(s);
    }

    /** The bus copy of People's lifecycle events for {@link PeopleHireListener} (same inbox consumer). */
    @Configuration(proxyBeanMethods = false)
    static class PeopleHireBusBridge {

        @Bean
        BusConsumer recPeopleHireStatusBus(PeopleHireListener listener, JsonMapper json) {
            return ListenerBridge.of(PeopleHireListener.CONSUMER, listener, json::readValue,
                    new ListenerBridge.Source(PeopleEvent.class, "people."));
        }
    }
}
