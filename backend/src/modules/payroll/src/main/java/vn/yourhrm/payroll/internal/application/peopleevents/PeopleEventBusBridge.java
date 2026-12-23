package vn.yourhrm.payroll.internal.application.peopleevents;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.ListenerBridge;

/**
 * The bus copy of the People events of {@link PeopleEventListener} goes through the same inbox consumer (a DUPLICATE
 * when the in-process listener already handled it, delivered / retried when it missed or failed).
 */
@Configuration(proxyBeanMethods = false)
class PeopleEventBusBridge {

    @Bean
    BusConsumer peopleEventIntakeBus(PeopleEventListener listener, JsonMapper json) {
        return ListenerBridge.of(PeopleEventListener.CONSUMER, listener, json::readValue,
                new ListenerBridge.Source(PeopleEvent.class, "people."));
    }
}
