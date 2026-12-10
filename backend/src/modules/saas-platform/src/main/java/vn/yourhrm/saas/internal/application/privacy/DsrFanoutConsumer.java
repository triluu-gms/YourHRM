package vn.yourhrm.saas.internal.application.privacy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.DataSubjectRequestOpened;
import vn.yourhrm.saas.internal.infra.privacy.DsrStore.DsrRow;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.Outcome;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.Request;

/**
 * The DSR fan-out (CO-07, US-SAAS-043): for {@code saas.DataSubjectRequestOpened}, calls every module
 * {@link DataSubjectRequestHandler} whose entry in {@code fanout_status} is PENDING or FAILED (ACCESS / PORTABILITY:
 * export part stored in the object store; ERASE: anonymisation outcome with legal hold), records each outcome in its
 * own SaaS transaction, then assembles the export archive. A handler that fails is recorded FAILED and the delivery
 * throws, so the bus retries only what is still open; DONE entries are never repeated, which makes the consumer
 * idempotent without an inbox row.
 */
@Component
class DsrFanoutConsumer implements BusConsumer {

    static final String NAME = "saas.DsrFanout";
    private static final Logger log = LoggerFactory.getLogger(DsrFanoutConsumer.class);
    private static final int MAX_ERROR = 300;

    private final DsrService dsr;
    private final JsonMapper json;

    DsrFanoutConsumer(DsrService dsr, JsonMapper json) {
        this.dsr = dsr;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(DataSubjectRequestOpened.TYPE);
    }

    @Override
    public void handle(BusEvent event) {
        UUID id = UUID.fromString(json.readTree(event.payload()).path("requestId").asString());
        Optional<DsrRow> found = dsr.forFanout(id);
        if (found.isEmpty() || !Set.of("APPROVED", "IN_PROGRESS").contains(found.get().status())) {
            return;
        }
        DsrRow r = found.get();
        JsonNode fanout = json.readTree(r.fanoutStatus());
        Request request = new Request(id, "DSR-" + id, r.subjectType(), r.subjectId());
        List<String> failed = new ArrayList<>();
        for (Map.Entry<String, JsonNode> e : fanout.properties()) {
            String status = e.getValue().path("status").asString("");
            if (!DsrService.PENDING.equals(status) && !DsrService.FAILED.equals(status)) {
                continue;
            }
            String module = e.getKey();
            Optional<DataSubjectRequestHandler> handler = dsr.handler(module);
            Map<String, Object> entry;
            try {
                if (handler.isEmpty()) {
                    throw new IllegalStateException("No DSR handler is registered for module " + module);
                }
                entry = DsrService.EXPORT_TYPES.contains(r.requestType())
                        ? dsr.storePart(id, module, handler.get().export(request))
                        : outcome(handler.get().erase(request));
            } catch (RuntimeException ex) {
                log.warn("DSR {} handler {} failed: {}", id, module, ex.getClass().getSimpleName());
                String m = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                entry = new LinkedHashMap<>();
                entry.put("status", DsrService.FAILED);
                entry.put("error", m.length() > MAX_ERROR ? m.substring(0, MAX_ERROR) : m);
                entry.put("attempts", e.getValue().path("attempts").asInt(0) + 1);
                failed.add(module);
            }
            dsr.recordOutcome(id, module, entry);
        }
        dsr.assembleArchive(id);
        if (!failed.isEmpty()) {
            throw new IllegalStateException("DSR " + id + ": handlers failed " + failed + "; retrying");
        }
    }

    private static Map<String, Object> outcome(Outcome o) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("status", o.status());
        if (o.mode() != null) {
            entry.put("mode", o.mode());
        }
        if (o.retainedUntil() != null) {
            entry.put("retainedUntil", o.retainedUntil().toString());
        }
        if (o.reason() != null) {
            entry.put("reason", o.reason());
        }
        entry.put("cleared", o.cleared() == null ? List.of() : o.cleared());
        entry.put("retained", o.retained() == null ? List.of() : o.retained());
        entry.put("at", String.valueOf(o.completedAt()));
        return entry;
    }
}
