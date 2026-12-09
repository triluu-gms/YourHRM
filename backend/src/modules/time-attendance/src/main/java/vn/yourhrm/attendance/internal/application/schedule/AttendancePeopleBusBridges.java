package vn.yourhrm.attendance.internal.application.schedule;

import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.people.api.AssignmentEvents.AssignmentChangeCancelled;
import vn.yourhrm.people.api.AssignmentEvents.AssignmentChanged;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.ListenerBridge;

/**
 * T&amp;A's projections of People's assignment and employment events on the event bus as a safety net
 * ({@link ListenerBridge}): {@link PeopleAssignmentListener} feeds two inbox consumers, so there is one bridge per
 * consumer, each limited to its events. The in-process path stays; the bus copy is a DUPLICATE when it was handled.
 */
@Configuration(proxyBeanMethods = false)
class AttendancePeopleBusBridges {

    private static final ListenerBridge.Source PEOPLE = new ListenerBridge.Source(PeopleEvent.class, "people.");
    private static final Set<Class<?>> ASSIGNMENT = Set.of(AssignmentChanged.class, AssignmentChangeCancelled.class);

    @Bean
    BusConsumer attAssignmentProjectionBus(PeopleAssignmentListener listener, JsonMapper json) {
        return ListenerBridge.of(PeopleInbound.ASSIGNMENT_CONSUMER, listener, json::readValue, ASSIGNMENT::contains,
                PEOPLE);
    }

    @Bean
    BusConsumer attEmploymentProjectionBus(PeopleAssignmentListener listener, JsonMapper json) {
        return ListenerBridge.of(PeopleInbound.EMPLOYMENT_CONSUMER, listener, json::readValue,
                type -> !ASSIGNMENT.contains(type), PEOPLE);
    }
}
