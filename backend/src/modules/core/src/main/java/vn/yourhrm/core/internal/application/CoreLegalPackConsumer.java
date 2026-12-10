package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.MinWageRegions;
import vn.yourhrm.core.internal.infra.CoreInbox;
import vn.yourhrm.core.internal.infra.CoreInbox.Outcome;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.legal.LegalParameterPackPublished;

/**
 * {@code saas.LegalParameterPackPublished} from the event bus, once per tenant (BR-CORE-007): when the admin-unit →
 * minimum-wage-region map changed, every location and legal entity is re-evaluated and a region change is published
 * where it moved ({@link MinWageRegions#recomputeAfterPackPublished}); each change is published in-process and
 * written to {@code core.outbox_event} ({@code core.LocationChanged} / {@code core.LegalEntityChanged} with a region
 * subtype). Deduped through {@code core.inbox_message}, so a redelivery publishes nothing twice; a failure is thrown
 * so the bus retries it.
 */
@Component
class CoreLegalPackConsumer implements BusConsumer {

    static final String NAME = "core.LegalPackApplied";

    private final MinWageRegions regions;
    private final CoreInbox inbox;
    private final JsonMapper json;

    CoreLegalPackConsumer(MinWageRegions regions, CoreInbox inbox, JsonMapper json) {
        this.regions = regions;
        this.inbox = inbox;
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
    @Transactional
    public void handle(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        List<String> keys = new ArrayList<>();
        p.path("changedKeys").forEach(k -> keys.add(k.asString()));
        JsonNode superseded = p.get("supersededPackVersion");
        JsonNode effective = p.get("effectiveDate");
        LegalParameterPackPublished pack = LegalParameterPackPublished.fromPublication(p.path("packVersion").asLong(),
                superseded == null || superseded.isNull() ? null : superseded.asLong(), keys,
                effective == null || effective.isNull() ? null : LocalDate.parse(effective.asString()));
        Outcome outcome = inbox.handle(NAME, event.eventId(), event.eventType(),
                () -> regions.recomputeAfterPackPublished(pack) > 0);
        if (outcome == Outcome.FAILED) {
            throw new IllegalStateException("Core could not recompute regions for pack " + pack.packVersion());
        }
    }
}
