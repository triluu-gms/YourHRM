package vn.yourhrm.attendance.internal.application.overtime;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.ListenerBridge;

/** T&amp;A's protected-worker projection on the event bus as a safety net ({@link ListenerBridge}, same inbox consumer). */
@Configuration(proxyBeanMethods = false)
class SpecialStatusBusBridges {

    @Bean
    BusConsumer attSpecialStatusProjectionBus(SpecialStatusListener listener, JsonMapper json) {
        return ListenerBridge.of(SpecialStatusListener.CONSUMER, listener, json::readValue,
                new ListenerBridge.Source(PeopleEvent.class, "people."));
    }
}
