package vn.yourhrm.saas.internal.application.golive;

import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.SaasInbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore.Plan;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * The opening-balance lock (BR-SAAS-088, US-SAAS-067, CO: {@code pay.PayrollRunStatusChanged}): the first REGULAR run
 * of a legal entity with an OPEN cut-over plan that reaches APPROVED (or PAID / CLOSED, should the APPROVED delivery be
 * lost) for a month from the go-live month on locks the plan. From then on Core's import engine refuses
 * opening-balance loads of the legal entity ({@link GoLiveService#check}) and corrections are adjustment batches.
 * Deduped through {@code saas.inbox_message}; the event is parsed as JSON, never as Payroll's class.
 */
@Component
class GoLiveLockConsumer implements BusConsumer {

    static final String NAME = "saas.OpeningBalanceLock";
    static final String EVENT = "pay.PayrollRunStatusChanged";
    private static final Set<String> LOCKING = Set.of("APPROVED", "PAID", "CLOSED");

    private final SaasInbox inbox;
    private final GoLiveStore store;
    private final JsonMapper json;

    GoLiveLockConsumer(SaasInbox inbox, GoLiveStore store, JsonMapper json) {
        this.inbox = inbox;
        this.store = store;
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
    @SaasTransactional
    public void handle(BusEvent event) {
        inbox.handle(NAME, event.eventId(), event.eventType(), () -> apply(event));
    }

    private boolean apply(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        if (!"REGULAR".equals(p.path("runType").asString("")) || !LOCKING.contains(p.path("status").asString(""))
                || p.path("legalEntityId").isMissingNode() || p.path("legalEntityId").isNull()) {
            return false;
        }
        UUID le = UUID.fromString(p.path("legalEntityId").asString());
        LocalDate month = LocalDate.parse(p.path("periodMonth").asString());
        Plan plan = store.planOf(le, true).orElse(null);
        if (plan == null || plan.locked() || month.isBefore(plan.goLiveMonth())) {
            return false;
        }
        return store.lock(plan.id(), UUID.fromString(p.path("runId").asString()), p.path("runNo").asString(""),
                month, event.eventId());
    }
}
