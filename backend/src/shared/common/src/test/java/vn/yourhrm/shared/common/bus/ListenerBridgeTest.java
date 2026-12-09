package vn.yourhrm.shared.common.bus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.event.TransactionalEventListener;

class ListenerBridgeTest {

    interface ItEvent {
        String eventType();
    }

    record Hired(UUID id, int n, List<String> tags) implements ItEvent {
        Hired {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }

        @Override
        public String eventType() {
            return "it.SomebodyHired";
        }
    }

    record Strict(UUID id) implements ItEvent {
        Strict {
            java.util.Objects.requireNonNull(id);
        }

        @Override
        public String eventType() {
            return "it.Other";
        }
    }

    record NotAnEvent(UUID id) {
    }

    static class Listener {
        final List<Object> seen = new ArrayList<>();
        final List<Boolean> delivering = new ArrayList<>();

        @TransactionalEventListener
        void on(Hired e) {
            seen.add(e);
            delivering.add(ListenerBridge.delivering());
            if (e.n() < 0) {
                throw new IllegalStateException("negative");
            }
        }

        @TransactionalEventListener
        void on(Strict e) {
            seen.add(e);
        }

        @TransactionalEventListener
        void on(NotAnEvent e) {
            seen.add(e);
        }

        void notAListener(Hired e) {
        }
    }

    final Listener listener = new Listener();
    final ListenerBridge bridge = ListenerBridge.of("it.Bridge", listener,
            (json, type) -> type == Hired.class
                    ? new Hired(UUID.fromString("00000000-0000-0000-0000-000000000001"), Integer.parseInt(json),
                            List.of("a"))
                    : new Strict(UUID.randomUUID()),
            new ListenerBridge.Source(ItEvent.class, "it."));

    @Test
    void bridgesOnlyListenerMethodsOfOutboxedRecords() {
        // eventType() of a record built from defaults; Strict refuses nulls, so its simple name is used
        assertThat(bridge.eventTypes()).containsExactlyInAnyOrder("it.SomebodyHired", "it.Strict");
        assertThat(bridge.name()).isEqualTo("it.Bridge");
    }

    @Test
    void deliversTheRecordAndFlagsTheBusDelivery() throws Exception {
        bridge.handle(event("it.SomebodyHired", "7"));
        assertThat(listener.seen).singleElement().isInstanceOf(Hired.class);
        assertThat(listener.delivering).containsExactly(true);
        assertThat(ListenerBridge.delivering()).isFalse();
        assertThatThrownBy(() -> bridge.handle(event("it.SomebodyHired", "-1")))
                .isInstanceOf(IllegalStateException.class).hasMessage("negative");
        assertThatThrownBy(() -> bridge.handle(event("it.Unknown", "1")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aListenerWithoutOutboxedEventsIsRefused() {
        assertThatThrownBy(() -> ListenerBridge.of("it.None", new Object(), (j, t) -> null,
                new ListenerBridge.Source(ItEvent.class, "it.")))
                .isInstanceOf(IllegalStateException.class);
    }

    static BusEvent event(String type, String payload) {
        return new BusEvent(UUID.randomUUID(), type, 1, "it", UUID.randomUUID(), null, "it", UUID.randomUUID(),
                Instant.now(), null, null, false, false, payload);
    }
}
