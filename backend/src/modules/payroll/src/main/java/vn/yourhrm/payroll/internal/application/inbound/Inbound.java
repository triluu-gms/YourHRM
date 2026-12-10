package vn.yourhrm.payroll.internal.application.inbound;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayInbox;
import vn.yourhrm.payroll.internal.infra.PayInbox.Outcome;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.shared.common.bus.ListenerBridge;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Entry of another module's event into Payroll: one Payroll transaction around the inbox dedupe and the handler
 * (which runs in a savepoint, so a failing handler leaves a FAILED inbox row and nothing else). Events of another
 * tenant than the current context are ignored; a failure never affects the publisher's committed change.
 */
@Component
public class Inbound {

    private static final Logger log = LoggerFactory.getLogger(Inbound.class);

    /** Applies the event; true when it changed something (PROCESSED), false when there was nothing (SKIPPED). */
    @FunctionalInterface
    public interface Handler {
        boolean apply(UUID eventId);
    }

    private final PayInbox inbox;
    private final Transactions tx;

    Inbound(PayInbox inbox, Transactions tx) {
        this.inbox = inbox;
        this.tx = tx;
    }

    public Outcome receive(String consumer, UUID tenantId, String eventType, Object event, Handler handler) {
        if (!TenantContext.isBound() || !TenantContext.current().tenantId().equals(tenantId)) {
            return Outcome.SKIPPED;
        }
        UUID id = inbox.contentId(eventType, event);
        Outcome outcome = tx.run(() -> inbox.handle(consumer, id, eventType, () -> handler.apply(id)));
        if (outcome == Outcome.FAILED) {
            if (ListenerBridge.delivering()) {
                // the bus copy of the event: fail the delivery so the bus retries it (back-off, then DEAD)
                throw new IllegalStateException(eventType + " failed in Payroll (" + consumer + ")");
            }
            log.warn("{} failed in Payroll ({}) and is kept as a dead letter", eventType, consumer);
        }
        return outcome;
    }

    /** The Payroll transaction boundary (a separate bean so the proxy applies). */
    @Component
    public static class Transactions {

        @PayTransactional
        public <T> T run(java.util.function.Supplier<T> work) {
            return work.get();
        }
    }
}
