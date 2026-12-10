package vn.yourhrm.payroll.internal.application.retro;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.api.AttendanceEvent;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.ListenerBridge;

/**
 * Retro detection on the event bus as a safety net ({@link ListenerBridge}, same inbox consumer as
 * {@link RetroListeners}): T&amp;A's {@code att.RetroDeltaCreated} and People's events.
 */
@Configuration(proxyBeanMethods = false)
class RetroBusBridges {

    private static final ListenerBridge.Source ATT = new ListenerBridge.Source(AttendanceEvent.class, "att.");
    private static final ListenerBridge.Source PEOPLE = new ListenerBridge.Source(PeopleEvent.class, "people.");

    @Bean
    BusConsumer retroDetectionBus(RetroListeners listener, JsonMapper json) {
        return ListenerBridge.of(RetroListeners.CONSUMER, listener, json::readValue, PEOPLE, ATT);
    }
}
