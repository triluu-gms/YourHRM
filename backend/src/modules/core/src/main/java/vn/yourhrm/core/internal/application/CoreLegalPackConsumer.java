package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.MinWageRegions;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.legal.LegalParameterPackPublished;

/**
 * {@code saas.LegalParameterPackPublished} from the event bus, once per tenant (BR-CORE-007): when the admin-unit →
 * minimum-wage-region map changed, every location and legal entity is re-evaluated and a region change is published
 * where it moved ({@link MinWageRegions#recomputeAfterPackPublished}). The recompute only reads; a redelivery
 * publishes the same region changes again, which their consumers dedupe by content.
 */
@Component
class CoreLegalPackConsumer implements BusConsumer {

    static final String NAME = "core.LegalPackApplied";

    private final MinWageRegions regions;
    private final JsonMapper json;

    CoreLegalPackConsumer(MinWageRegions regions, JsonMapper json) {
        this.regions = regions;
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
    public void handle(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        List<String> keys = new ArrayList<>();
        p.path("changedKeys").forEach(k -> keys.add(k.asString()));
        JsonNode superseded = p.get("supersededPackVersion");
        JsonNode effective = p.get("effectiveDate");
        regions.recomputeAfterPackPublished(LegalParameterPackPublished.fromPublication(p.path("packVersion").asLong(),
                superseded == null || superseded.isNull() ? null : superseded.asLong(), keys,
                effective == null || effective.isNull() ? null : LocalDate.parse(effective.asString())));
    }
}
