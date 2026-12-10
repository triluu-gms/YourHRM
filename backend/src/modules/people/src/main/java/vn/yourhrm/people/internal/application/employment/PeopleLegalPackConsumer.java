package vn.yourhrm.people.internal.application.employment;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.people.api.EmploymentJobs;
import vn.yourhrm.people.api.IntegrationInbox.Outcome;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.internal.infra.integration.HrInbox;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.legal.LegalParameterPackPublished;

/**
 * {@code saas.LegalParameterPackPublished} from the event bus, once per tenant: when
 * {@code insurance.multi_contract_rule} changed, the insurance participation of live employments is re-derived
 * ({@link EmploymentJobs#onLegalPackPublished}, US-PPL-023). Deduped through {@code hr.inbox_message}; a failure is
 * thrown so the bus retries it.
 */
@Component
class PeopleLegalPackConsumer implements BusConsumer {

    static final String NAME = "people.LegalPackApplied";

    private final HrInbox inbox;
    private final EmploymentJobs jobs;
    private final JsonMapper json;

    PeopleLegalPackConsumer(HrInbox inbox, EmploymentJobs jobs, JsonMapper json) {
        this.inbox = inbox;
        this.jobs = jobs;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(LegalParameterPackPublished.EVENT_TYPE);
    }

    @Override
    public GlobalDelivery globalDelivery() {
        return GlobalDelivery.EACH_TENANT;
    }

    @Override
    @HrTransactional
    public void handle(BusEvent event) {
        LegalParameterPackPublished pack = parse(event.payload());
        Outcome outcome = inbox.handle(NAME, event.eventId(), event.eventType(),
                () -> jobs.onLegalPackPublished(pack) > 0);
        if (outcome == Outcome.FAILED) {
            throw new IllegalStateException("People could not apply legal pack " + pack.packVersion());
        }
    }

    private LegalParameterPackPublished parse(String payload) {
        JsonNode p = json.readTree(payload);
        List<String> keys = new ArrayList<>();
        p.path("changedKeys").forEach(k -> keys.add(k.asString()));
        JsonNode superseded = p.get("supersededPackVersion");
        JsonNode effective = p.get("effectiveDate");
        return LegalParameterPackPublished.fromPublication(p.path("packVersion").asLong(),
                superseded == null || superseded.isNull() ? null : superseded.asLong(), keys,
                effective == null || effective.isNull() ? null : LocalDate.parse(effective.asString()));
    }
}
