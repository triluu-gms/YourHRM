package vn.yourhrm.support;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * A bus consumer for tests ({@code core.ItBusProbe}): records every delivery with the context it ran in, and fails
 * while the payload says {@code "fail": true}. Its event types exist only in tests.
 */
public class TestBusProbe implements BusConsumer {

    public static final String TENANT_EVENT = "core.ItBusProbe";
    public static final String GLOBAL_EVENT = "saas.ItBusProbe";

    /** One delivery: the event, the tenant bound (null for none) and whether a platform context was bound. */
    public record Call(UUID eventId, UUID boundTenant, boolean platform) {
    }

    private final List<Call> calls = new CopyOnWriteArrayList<>();

    @Override
    public String name() {
        return "core.ItBusProbe";
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(TENANT_EVENT, GLOBAL_EVENT);
    }

    @Override
    public void handle(BusEvent event) {
        calls.add(new Call(event.eventId(), TenantContext.optional().map(TenantContext::tenantId).orElse(null),
                PlatformContext.isBound()));
        if (event.payload().contains("\"fail\": true")) {
            throw new IllegalStateException("probe told to fail");
        }
    }

    public List<Call> calls(UUID eventId) {
        return calls.stream().filter(c -> c.eventId().equals(eventId)).toList();
    }
}
