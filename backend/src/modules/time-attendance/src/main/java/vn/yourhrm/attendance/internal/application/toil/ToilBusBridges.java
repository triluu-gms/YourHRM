package vn.yourhrm.attendance.internal.application.toil;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.ListenerBridge;

/** The TOIL settlement on termination on the event bus as a safety net ({@link ListenerBridge}, same inbox consumer). */
@Configuration(proxyBeanMethods = false)
class ToilBusBridges {

    @Bean
    BusConsumer attToilTerminationBus(ToilTerminationListener listener, JsonMapper json) {
        return ListenerBridge.of(ToilTerminationListener.CONSUMER, listener, json::readValue,
                new ListenerBridge.Source(PeopleEvent.class, "people."));
    }
}
