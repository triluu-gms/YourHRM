package vn.yourhrm.payroll.internal.application.inbound;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.api.AttendanceEvent;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.ListenerBridge;

/**
 * Payroll's projections of People and T&amp;A events on the event bus as a safety net ({@link ListenerBridge}): the
 * in-process listeners stay; the bus copy of each event goes through the same inbox consumer, so it is a DUPLICATE
 * when the listener already handled it and is delivered / retried when the listener missed or failed it.
 */
@Configuration(proxyBeanMethods = false)
class PayrollInboundBusBridges {

    private static final ListenerBridge.Source PEOPLE = new ListenerBridge.Source(PeopleEvent.class, "people.");

    private static final ListenerBridge.Source ATT = new ListenerBridge.Source(AttendanceEvent.class, "att.");

    @Bean
    BusConsumer peopleProjectionBus(PeopleListener listener, JsonMapper json) {
        return ListenerBridge.of(PeopleListener.CONSUMER, listener, json::readValue, PEOPLE);
    }

    @Bean
    BusConsumer payGroupAssignmentBus(PayGroupAssignmentListener listener, JsonMapper json) {
        return ListenerBridge.of(PayGroupAssignmentListener.CONSUMER, listener, json::readValue, PEOPLE);
    }

    @Bean
    BusConsumer attendanceResultProjectionBus(AttendanceListener listener, JsonMapper json) {
        return ListenerBridge.of(AttendanceListener.CONSUMER, listener, json::readValue, ATT);
    }
}
