package vn.yourhrm.saas.internal.application.bus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.bus.BusConsumer;

/**
 * The bus subscriptions, compiled at start-up from every {@link BusConsumer} bean of every module (ADR-0004 rev. 2:
 * subscriptions are declared in code). SaaS finds them through the shared interface, so it depends on no module.
 */
@Component
public class ConsumerRegistry {

    private static final Pattern NAME = Pattern.compile("^[a-z]+\\.[A-Z][A-Za-z0-9]+$");

    private final Map<String, BusConsumer> byName = new TreeMap<>();
    private final Map<String, List<String>> byEventType = new TreeMap<>();

    public ConsumerRegistry(List<BusConsumer> consumers) {
        for (BusConsumer c : consumers) {
            if (!NAME.matcher(c.name()).matches()) {
                throw new IllegalStateException("Bus consumer name " + c.name() + " is not <module>.<Purpose>");
            }
            if (byName.put(c.name(), c) != null) {
                throw new IllegalStateException("Two bus consumers are named " + c.name());
            }
            c.eventTypes().forEach(t -> byEventType.computeIfAbsent(t, k -> new ArrayList<>()).add(c.name()));
        }
        byEventType.replaceAll((k, v) -> List.copyOf(v.stream().sorted().toList()));
    }

    /** Consumer names subscribed to {@code eventType}, sorted; empty when nobody listens. */
    public List<String> consumersOf(String eventType) {
        return byEventType.getOrDefault(eventType, List.of());
    }

    /** Whether the consumer gets platform-wide events once per tenant ({@code EACH_TENANT}). */
    public boolean perTenant(String name) {
        BusConsumer c = byName.get(name);
        return c != null && c.globalDelivery() == BusConsumer.GlobalDelivery.EACH_TENANT;
    }

    public Optional<BusConsumer> consumer(String name) {
        return Optional.ofNullable(byName.get(name));
    }
}
