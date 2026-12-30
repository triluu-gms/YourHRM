package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.WorkflowWorkingCalendar;
import vn.yourhrm.core.internal.domain.SlaCalendar;

/**
 * Due times and reminder times of workflow tasks in working time (BR-CORE-057) on the request's working calendar
 * (C-14 {@link WorkflowWorkingCalendar}, fallback Monday to Friday).
 */
@Component
public class WorkflowSlaClock {

    private final ObjectProvider<WorkflowWorkingCalendar> calendars;

    public WorkflowSlaClock(ObjectProvider<WorkflowWorkingCalendar> calendars) {
        this.calendars = calendars;
    }

    SlaCalendar calendar(UUID legalEntityId, UUID locationId) {
        WorkflowWorkingCalendar c = calendars.getIfAvailable(() -> WorkflowWorkingCalendar.MONDAY_TO_FRIDAY);
        // P2C Dev1: T&A answers per day from its holiday calendars (one query each); remember the days of this calculation
        Map<LocalDate, Boolean> seen = new HashMap<>();
        return new SlaCalendar(d -> seen.computeIfAbsent(d, x -> c.isWorkingDay(legalEntityId, locationId, x)));
    }

    /** The due time of a task assigned at {@code assignedAt}, or null without an SLA. */
    public Instant due(Instant assignedAt, Integer slaHours, UUID legalEntityId, UUID locationId) {
        return slaHours == null ? null : calendar(legalEntityId, locationId).addWorkingHours(assignedAt, slaHours);
    }

    /** The time of reminder number {@code sent + 1}, if the step has one. */
    public Optional<Instant> nextReminder(Instant assignedAt, List<Integer> reminderHours, int sent,
            UUID legalEntityId, UUID locationId) {
        if (sent >= reminderHours.size()) {
            return Optional.empty();
        }
        return Optional.of(calendar(legalEntityId, locationId).addWorkingHours(assignedAt, reminderHours.get(sent)));
    }

    public double workingHoursBetween(Instant from, Instant to, UUID legalEntityId, UUID locationId) {
        return calendar(legalEntityId, locationId).workingHoursBetween(from, to);
    }
}
