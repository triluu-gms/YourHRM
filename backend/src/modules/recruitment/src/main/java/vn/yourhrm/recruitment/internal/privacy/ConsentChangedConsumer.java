package vn.yourhrm.recruitment.internal.privacy;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.recruitment.internal.hire.HireInbox;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * Bus consumer {@value #NAME} of {@code saas.ConsentChanged} (C22): refreshes the cached status of a candidate's
 * consent reference for the {@code rec.*} purposes. Other subjects / purposes are SKIPPED. The registry stays the
 * authority ({@link CandidateConsents#hasConsent}). Read from the payload JSON, so Recruitment needs no SaaS class.
 */
@Component
class ConsentChangedConsumer implements BusConsumer {

    static final String NAME = "rec.ConsentChanged";
    static final String TYPE = "saas.ConsentChanged";

    private final HireInbox inbox;
    private final CandidateConsents consents;
    private final JsonMapper json;

    ConsentChangedConsumer(HireInbox inbox, CandidateConsents consents, JsonMapper json) {
        this.inbox = inbox;
        this.consents = consents;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(TYPE);
    }

    @Override
    public void handle(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        HireInbox.Outcome outcome = inbox.receive(NAME, event.eventId(), event.eventType(), () -> {
            String purpose = CandidateConsents.purposeOf(text(p, "purposeCode"));
            if (!"CANDIDATE".equals(text(p, "subjectType")) || purpose == null) {
                return false;
            }
            String at = text(p, "changedAt");
            return consents.changed(UUID.fromString(text(p, "subjectId")),
                    text(p, "consentId") == null ? null : UUID.fromString(text(p, "consentId")), purpose,
                    text(p, "status"), at == null ? null : Instant.parse(at));
        });
        if (outcome == HireInbox.Outcome.FAILED) {
            throw new IllegalStateException(TYPE + " failed in Recruitment (" + NAME + ")");
        }
    }

    private static String text(JsonNode p, String field) {
        JsonNode n = p.get(field);
        return n == null || n.isNull() ? null : n.asString();
    }
}
