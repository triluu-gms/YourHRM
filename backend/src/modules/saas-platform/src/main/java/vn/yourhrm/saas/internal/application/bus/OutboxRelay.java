package vn.yourhrm.saas.internal.application.bus;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.infra.bus.BusStore;
import vn.yourhrm.saas.internal.infra.bus.BusStore.OutboxRow;
import vn.yourhrm.saas.internal.infra.bus.RelayDb;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * The outbox relay of the Phase-1 bus (ADR-0004 rev. 2): for every unpublished row of every module's outbox, one
 * {@code bus.Deliver} job per subscribed consumer, enqueued in the same transaction that sets {@code published_at}.
 * Leader-less ({@code FOR UPDATE SKIP LOCKED}): several instances can relay at once. A row nobody subscribes to is
 * just marked published. Global rows (sentinel tenant) become one sentinel-tenant job per {@code ONCE} consumer and one
 * job per live tenant per {@code EACH_TENANT} consumer ({@code saas.enqueue_event_fanout}).
 */
@Component
public class OutboxRelay {

    private final BusStore store;
    private final ConsumerRegistry registry;
    private final TransactionTemplate tx;
    private final List<String> schemas;
    private final String cluster;
    private volatile UUID globalTenant;

    public OutboxRelay(BusStore store, ConsumerRegistry registry, @Qualifier(RelayDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.bus.schemas:saas,core,hr,att,pay,rec}") String schemas,
            @Value("${yhrm.bus.cluster:local}") String cluster) {
        this.store = store;
        this.registry = registry;
        this.tx = new TransactionTemplate(tm);
        this.schemas = Arrays.stream(schemas.split(",")).map(String::strip).filter(s -> !s.isEmpty())
                .map(BusStore::checkedSchema).toList();
        this.cluster = cluster;
    }

    /** One batch per schema; returns the number of rows published. */
    public int relayOnce(int batch) {
        int total = 0;
        for (String schema : schemas) {
            total += relay(schema, batch);
        }
        return total;
    }

    /** Relays until every outbox is drained (tests, catching up after a pause). */
    public int drain(int batch) {
        int total = 0;
        int n;
        do {
            n = relayOnce(batch);
            total += n;
        } while (n > 0);
        return total;
    }

    private UUID globalTenant() {
        if (globalTenant == null) {
            globalTenant = store.globalTenantId();
        }
        return globalTenant;
    }

    private int relay(String schema, int batch) {
        try {
            Integer n = PlatformContext.call("bus-relay", () -> tx.execute(st -> {
                List<OutboxRow> rows = store.lockUnpublished(schema, batch);
                for (OutboxRow row : rows) {
                    List<String> consumers = registry.consumersOf(row.eventType());
                    if (!consumers.isEmpty() && row.tenantId().equals(globalTenant())) {
                        List<String> each = consumers.stream().filter(registry::perTenant).toList();
                        List<String> once = consumers.stream().filter(c -> !registry.perTenant(c)).toList();
                        if (!each.isEmpty()) {
                            store.enqueueFanOut(cluster, schema, row, each);
                        }
                        if (!once.isEmpty()) {
                            store.enqueue(cluster, schema, row, once);
                        }
                    } else if (!consumers.isEmpty()) {
                        store.enqueue(cluster, schema, row, consumers);
                    }
                    store.markPublished(schema, row);
                }
                return rows.size();
            }));
            return n == null ? 0 : n;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
