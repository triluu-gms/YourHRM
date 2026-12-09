package vn.yourhrm.payroll.internal.application.legal;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs.OverridesActivated;
import vn.yourhrm.payroll.internal.application.inbound.Inbound;
import vn.yourhrm.payroll.internal.infra.PayInbox.Outcome;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@code saas.LegalParameterOverridesActivated} from the event bus (tenant event, US-SAAS-034): the tenant's new ACTIVE
 * override set changes legal values like a pack, so calculated runs with an older override version become stale and
 * approved runs the change reaches become retro cases ({@link PayrollLegalPackJobs#onOverridesActivated}). Deduped
 * through Payroll's inbox; a failure is thrown so the bus retries it.
 */
@Component
class PayrollLegalOverrideConsumer implements BusConsumer {

    static final String NAME = "pay.LegalOverridesApplied";
    static final String EVENT = "saas.LegalParameterOverridesActivated";

    private final Inbound inbound;
    private final PayrollLegalPackJobs jobs;
    private final JsonMapper json;

    PayrollLegalOverrideConsumer(Inbound inbound, PayrollLegalPackJobs jobs, JsonMapper json) {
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
        return Set.of(EVENT);
    }

    @Override
    public void handle(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        Set<String> keys = new HashSet<>();
        p.path("changedKeys").forEach(k -> keys.add(k.asString()));
        JsonNode effective = p.get("effectiveDate");
        Set<UUID> legalEntities = new HashSet<>();
        p.path("legalEntityIds").forEach(le -> legalEntities.add(UUID.fromString(le.asString())));
        JsonNode tenantWide = p.get("tenantWide");
        // an event written before these fields existed concerns the whole tenant
        OverridesActivated activated = new OverridesActivated(p.path("overrideVersion").asInt(), keys,
                effective == null || effective.isNull() ? null : LocalDate.parse(effective.asString()),
                tenantWide == null || tenantWide.isNull() || tenantWide.asBoolean(), legalEntities);
        Outcome outcome = inbound.receive(NAME, TenantContext.current().tenantId(), event.eventType(), activated,
                id -> !jobs.onOverridesActivated(activated).relevantKeys().isEmpty());
        if (outcome == Outcome.FAILED) {
            throw new IllegalStateException("Payroll could not apply override version " + activated.overrideVersion());
        }
    }
}
