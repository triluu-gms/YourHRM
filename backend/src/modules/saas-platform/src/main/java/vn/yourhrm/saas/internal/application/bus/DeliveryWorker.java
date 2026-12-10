package vn.yourhrm.saas.internal.application.bus;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.bus.BusStore;
import vn.yourhrm.saas.internal.infra.bus.BusStore.Job;
import vn.yourhrm.saas.internal.infra.bus.RelayDb;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The delivery worker of the Phase-1 bus (ADR-0004 rev. 2): claims {@code bus.Deliver} jobs of queue {@code events}
 * ({@code saas.claim_jobs}: fair share across tenants, at most one running job per consumer × aggregate lane, oldest
 * first), reads the event through the relay connection (the job holds only a pointer), and calls the consumer with the
 * event's tenant bound (or {@code PlatformContext} for a global event; the job's tenant for a global event fanned out
 * to an {@code EACH_TENANT} consumer). Success → SUCCEEDED; failure → READY again
 * after an exponential back-off (base {@code yhrm.bus.backoff}, at most 10 min), DEAD after
 * {@code yhrm.bus.max-attempts}. A job whose pointer does not match a real event of its tenant, of a type its consumer
 * subscribes to, is DEAD at once (a module role can insert jobs; it cannot make the bus deliver what it should not).
 */
@Component
public class DeliveryWorker {

    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);
    private static final int MAX_ERROR = 500;
    private static final Duration MAX_BACKOFF = Duration.ofMinutes(10);

    /** A delivery that must not be retried (forged or dangling pointer). */
    static final class PoisonDelivery extends RuntimeException {
        private static final long serialVersionUID = 1L;

        PoisonDelivery(String message) {
            super(message);
        }
    }

    private final BusStore store;
    private final ConsumerRegistry registry;
    private final TransactionTemplate saasTx;
    private final TransactionTemplate relayTx;
    private final JsonMapper json;
    private final String workerId;
    private final int maxAttempts;
    private final Duration backoff;
    private final Duration stale;
    private final int tenantCap;
    private volatile UUID globalTenant;

    public DeliveryWorker(BusStore store, ConsumerRegistry registry,
            @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm,
            @Qualifier(RelayDb.TX) PlatformTransactionManager relayTm, JsonMapper json,
            @Value("${yhrm.bus.max-attempts:10}") int maxAttempts,
            @Value("${yhrm.bus.backoff:1s}") Duration backoff,
            @Value("${yhrm.bus.stale-after:5m}") Duration stale,
            @Value("${yhrm.bus.tenant-cap:2}") int tenantCap) {
        this.store = store;
        this.registry = registry;
        this.saasTx = new TransactionTemplate(saasTm);
        this.relayTx = new TransactionTemplate(relayTm);
        this.relayTx.setReadOnly(true);
        this.json = json;
        this.workerId = "bus-" + UUID.randomUUID().toString().substring(0, 8);
        this.maxAttempts = maxAttempts;
        this.backoff = backoff;
        this.stale = stale;
        this.tenantCap = tenantCap;
    }

    /** Claims and delivers up to {@code limit} jobs; returns how many were claimed. */
    public int deliverOnce(int limit) {
        List<Job> jobs = platform("bus-claim", () -> saasTx.execute(st -> {
            store.requeueStale(stale);
            return store.claim(workerId, limit, tenantCap);
        }));
        jobs.forEach(this::deliver);
        return jobs.size();
    }

    /** Delivers until no job is ready (tests, catching up). Jobs waiting for a back-off are not waited for. */
    public int drain(int limit) {
        int total = 0;
        int n;
        do {
            n = deliverOnce(limit);
            total += n;
        } while (n > 0);
        return total;
    }

    private void deliver(Job job) {
        String consumerName = null;
        try {
            JsonNode p = json.readTree(job.payload());
            consumerName = p.path("consumer").asString();
            BusConsumer consumer = registry.consumer(consumerName)
                    .orElseThrow(() -> new PoisonDelivery("no consumer of that name"));
            String eventType = p.path("event_type").asString();
            if (!consumer.eventTypes().contains(eventType)) {
                throw new PoisonDelivery("the consumer does not subscribe to " + eventType);
            }
            String schema = BusStore.checkedSchema(p.path("source_schema").asString());
            UUID eventId = UUID.fromString(p.path("event_id").asString());
            String createdAt = p.path("event_created_at").asString();
            UUID global = globalTenant();
            BusEvent event = platform("bus-read", () -> relayTx.execute(
                    st -> store.readEvent(schema, eventId, createdAt, global)))
                    .orElseThrow(() -> new PoisonDelivery("the event is not in the outbox (retention?)"));
            boolean fanOut = event.global() && !job.tenantId().equals(global)
                    && consumer.globalDelivery() == BusConsumer.GlobalDelivery.EACH_TENANT;
            if (!event.eventType().equals(eventType) || !(fanOut || event.tenantId().equals(job.tenantId()))) {
                throw new PoisonDelivery("the pointer does not match the event");
            }
            RequestOrigin origin = new RequestOrigin(RequestOrigin.SYSTEM, null, null,
                    event.correlationId() == null ? event.eventId().toString() : event.correlationId());
            if (event.global() && !fanOut) {
                PlatformContext.call("bus:" + consumer.name(), () -> RequestOrigin.callWith(origin, () -> {
                    consumer.handle(event);
                    return null;
                }));
            } else {
                TenantContext.callWith(new TenantContext(job.tenantId(), null, "bus:" + consumer.name(),
                        job.id().toString(), null), () -> RequestOrigin.callWith(origin, () -> {
                            consumer.handle(event);
                            return null;
                        }));
            }
            inTenant(job.tenantId(), () -> store.succeed(job.tenantId(), job.id()));
        } catch (Exception e) {
            boolean poison = e instanceof PoisonDelivery || e instanceof IllegalArgumentException;
            Instant retryAt = poison || job.attempts() >= maxAttempts ? null : Instant.now().plus(delay(job.attempts()));
            String m = e.getClass().getSimpleName() + ": " + e.getMessage();
            log.warn("Bus delivery {} to {} failed (attempt {}{}): {}", job.id(), consumerName, job.attempts(),
                    retryAt == null ? ", DEAD" : "", e.getClass().getSimpleName());
            inTenant(job.tenantId(), () -> store.fail(job.tenantId(), job.id(),
                    m.length() > MAX_ERROR ? m.substring(0, MAX_ERROR) : m, retryAt));
        }
    }

    Duration delay(int attempts) {
        long factor = 1L << Math.min(Math.max(attempts - 1, 0), 20);
        Duration d = backoff.multipliedBy(factor);
        return d.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : d;
    }

    private UUID globalTenant() {
        if (globalTenant == null) {
            globalTenant = platform("bus-read", () -> relayTx.execute(st -> store.globalTenantId()));
        }
        return globalTenant;
    }

    private void inTenant(UUID tenantId, Runnable op) {
        try {
            TenantContext.callWith(new TenantContext(tenantId, null, "bus", null, null),
                    () -> saasTx.execute(st -> {
                        op.run();
                        return null;
                    }));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T> T platform(String purpose, java.util.concurrent.Callable<T> op) {
        try {
            return PlatformContext.call(purpose, op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
