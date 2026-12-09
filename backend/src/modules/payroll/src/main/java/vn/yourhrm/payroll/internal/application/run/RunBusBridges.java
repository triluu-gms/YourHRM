package vn.yourhrm.payroll.internal.application.run;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.api.AttendanceEvent;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.ListenerBridge;

/**
 * The run's reactions to T&amp;A period events on the event bus as a safety net ({@link ListenerBridge}, same inbox
 * consumer). Core's {@code WorkflowCompleted} is not outboxed and stays in-process.
 */
@Configuration(proxyBeanMethods = false)
class RunBusBridges {

    private static final ListenerBridge.Source ATT = new ListenerBridge.Source(AttendanceEvent.class, "att.");

    @Bean
    BusConsumer runAttendanceBus(RunListeners listener, JsonMapper json) {
        return ListenerBridge.of(RunListeners.CONSUMER, listener, json::readValue, ATT);
    }
}
