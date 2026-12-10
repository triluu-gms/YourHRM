package vn.yourhrm.payroll.internal.application.settlement;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.ListenerBridge;

/** Final-settlement triggers on the event bus as a safety net ({@link ListenerBridge}, same inbox consumer). */
@Configuration(proxyBeanMethods = false)
class SettlementBusBridges {

    private static final ListenerBridge.Source PEOPLE = new ListenerBridge.Source(PeopleEvent.class, "people.");

    @Bean
    BusConsumer finalSettlementBus(SettlementListeners listener, JsonMapper json) {
        return ListenerBridge.of(SettlementListeners.CONSUMER, listener, json::readValue, PEOPLE);
    }
}
