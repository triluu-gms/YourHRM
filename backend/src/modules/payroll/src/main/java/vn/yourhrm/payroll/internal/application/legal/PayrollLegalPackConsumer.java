package vn.yourhrm.payroll.internal.application.legal;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs;
import vn.yourhrm.payroll.internal.application.inbound.Inbound;
import vn.yourhrm.payroll.internal.infra.PayInbox.Outcome;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.legal.LegalParameterPackPublished;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@code saas.LegalParameterPackPublished} from the event bus, once per tenant (P10 step 5, US-PAY-026, P13-07):
 * calculated runs not approved yet become stale, approved / paid / closed runs the change reaches become retro cases
 * ({@link PayrollLegalPackJobs}). Deduped through Payroll's inbox; a failure is left FAILED there and thrown, so the
 * bus retries it.
 */
@Component
class PayrollLegalPackConsumer implements BusConsumer {

    static final String NAME = "pay.LegalPackApplied";

    private final Inbound inbound;
    private final PayrollLegalPackJobs jobs;
    private final JsonMapper json;

    PayrollLegalPackConsumer(Inbound inbound, PayrollLegalPackJobs jobs, JsonMapper json) {
        this.inbound = inbound;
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
    public void handle(BusEvent event) {
        LegalParameterPackPublished pack = parse(json, event.payload());
        Outcome outcome = inbound.receive(NAME, TenantContext.current().tenantId(), event.eventType(), pack,
                id -> !jobs.onLegalPackPublished(pack).relevantKeys().isEmpty());
        if (outcome == Outcome.FAILED) {
            throw new IllegalStateException("Payroll could not apply legal pack " + pack.packVersion());
        }
    }

    /** The bus payload of {@code saas.LegalParameterPackPublished} as the shared record. */
    static LegalParameterPackPublished parse(JsonMapper json, String payload) {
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
