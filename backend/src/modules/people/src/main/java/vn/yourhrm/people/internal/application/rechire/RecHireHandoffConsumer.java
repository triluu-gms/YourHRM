package vn.yourhrm.people.internal.application.rechire;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.people.api.IntegrationInbox.Outcome;
import vn.yourhrm.people.internal.application.rechire.HireHandoffService.Received;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.internal.infra.integration.HrInbox;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * Bus consumer {@value #NAME} of Recruitment's hand-off events (P2C, BR-PPL-050..053, IN-11), parsed by CONTRACT from
 * the JSON payload (People may not depend on the Recruitment module, which depends on People): {@code rec.CandidateHired},
 * {@code rec.InternalTransferAccepted}, {@code rec.HireAmended} and {@code rec.HireWithdrawn} (payloads v1 as in
 * {@code vn.yourhrm.recruitment.api}). Deduped in {@code hr.inbox_message}; a failure is thrown so the bus retries.
 * The payload has no P3 and no salary (D7): HR pulls them when accepting the hand-off.
 */
@Component
class RecHireHandoffConsumer implements BusConsumer {

    static final String NAME = "people.RecHireHandoff";
    static final String CANDIDATE_HIRED = "rec.CandidateHired";
    static final String INTERNAL_TRANSFER = "rec.InternalTransferAccepted";
    static final String AMENDED = "rec.HireAmended";
    static final String WITHDRAWN = "rec.HireWithdrawn";

    private final HrInbox inbox;
    private final HireHandoffService handoffs;
    private final JsonMapper json;

    RecHireHandoffConsumer(HrInbox inbox, HireHandoffService handoffs, JsonMapper json) {
        this.inbox = inbox;
        this.handoffs = handoffs;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(CANDIDATE_HIRED, INTERNAL_TRANSFER, AMENDED, WITHDRAWN);
    }

    @Override
    @HrTransactional
    public void handle(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        Outcome outcome = inbox.handle(NAME, event.eventId(), event.eventType(), () -> switch (event.eventType()) {
            case CANDIDATE_HIRED, INTERNAL_TRANSFER -> handoffs.received(received(event.eventType(), p, event));
            case AMENDED -> handoffs.amended(uuid(p, "hireId"), p.path("amendSeq").asInt(),
                    p.hasNonNull("offerVersion") ? p.get("offerVersion").asInt() : null,
                    date(p.path("assignment"), "startDate"),
                    p.hasNonNull("assignment") ? json.writeValueAsString(p.get("assignment")) : null,
                    strings(p.path("changedGroups")));
            case WITHDRAWN -> handoffs.withdrawn(uuid(p, "hireId"), text(p, "reasonCode"));
            default -> false;
        });
        if (outcome == Outcome.FAILED) {
            throw new IllegalStateException(event.eventType() + " failed in People (" + NAME + ")");
        }
    }

    private Received received(String type, JsonNode p, BusEvent event) {
        JsonNode person = p.path("person");
        JsonNode asg = p.path("assignment");
        JsonNode ctx = p.path("context");
        boolean transfer = INTERNAL_TRANSFER.equals(type);
        List<UUID> consents = new ArrayList<>();
        p.path("consentRefIds").forEach(n -> consents.add(UUID.fromString(n.asString())));
        UUID le = uuid(p, "legalEntityId") != null ? uuid(p, "legalEntityId") : event.legalEntityId();
        return new Received(uuid(p, "hireId"), transfer ? "INTERNAL_TRANSFER" : "NEW_HIRE", le,
                uuid(p, "applicationId"), uuid(p, "candidateId"), uuid(p, "offerId"),
                p.hasNonNull("offerVersion") ? p.get("offerVersion").asInt() : null, uuid(p, "requisitionId"),
                uuid(p, "matchedPersonId"), transfer ? uuid(p, "employmentId") : uuid(p, "matchedEmploymentId"),
                text(person, "familyName"), text(person, "middleName"), text(person, "givenName"),
                text(person, "fullName"), date(person, "birthDate"), text(person, "genderCode"),
                text(person, "nationalityCode"), date(asg, "startDate"),
                asg.isMissingNode() || asg.isNull() ? "{}" : json.writeValueAsString(asg),
                p.path("workPermitRequired").asBoolean(false), strings(p.path("availableGroups")), consents,
                text(ctx, "sourceChannel"));
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    private static String text(JsonNode p, String field) {
        JsonNode n = p == null ? null : p.get(field);
        return n == null || n.isNull() ? null : n.asString();
    }

    private static UUID uuid(JsonNode p, String field) {
        String s = text(p, field);
        return s == null ? null : UUID.fromString(s);
    }

    private static LocalDate date(JsonNode p, String field) {
        String s = text(p, field);
        return s == null ? null : LocalDate.parse(s);
    }
}
