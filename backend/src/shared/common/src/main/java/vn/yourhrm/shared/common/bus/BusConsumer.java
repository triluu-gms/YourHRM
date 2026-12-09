package vn.yourhrm.shared.common.bus;

import java.util.Set;

/**
 * A subscriber of the Phase-1 event bus, declared in code (a Spring bean; the bus compiles the registry at start-up).
 * For every outbox event of one of {@link #eventTypes()} the relay enqueues one {@code bus.Deliver} job for this
 * consumer (idempotency {@code name:event_id}, ordered per {@code name:aggregate_id}), and the delivery worker calls
 * {@link #handle} at least once.
 *
 * <p>{@link #handle} runs with the event's tenant bound ({@code TenantContext}, no user), or {@code PlatformContext}
 * for a platform-wide event. It opens its own module transaction, on its own pool and role, and dedupes through its
 * module's inbox on ({@link #name()}, event id). Throwing makes the bus retry with back-off and, after the last
 * attempt, park the delivery as DEAD.
 *
 * <p>A platform-wide event (outbox row of the sentinel tenant, {@link BusEvent#global()}) is delivered once under
 * {@code PlatformContext} by default. A consumer that applies it to each tenant's own data declares
 * {@link GlobalDelivery#EACH_TENANT}: the bus then delivers it once per live tenant (TRIAL, ACTIVE, SUSPENDED), with
 * that tenant bound in {@code TenantContext}; the event itself still carries the sentinel tenant.
 */
public interface BusConsumer {

    /** How a platform-wide event reaches this consumer. */
    enum GlobalDelivery {
        /** Once, under {@code PlatformContext}. */
        ONCE,
        /** Once per live tenant, under that tenant's {@code TenantContext}. */
        EACH_TENANT
    }

    /** Stable consumer name, {@code <module>.<Purpose>}, e.g. {@code saas.BillableHeadcount}. Never renamed. */
    String name();

    /** Event types consumed, e.g. {@code people.HeadcountSnapshotTaken}. */
    Set<String> eventTypes();

    /** {@link GlobalDelivery#ONCE} unless the consumer applies global events per tenant. */
    default GlobalDelivery globalDelivery() {
        return GlobalDelivery.ONCE;
    }

    void handle(BusEvent event) throws Exception;
}
