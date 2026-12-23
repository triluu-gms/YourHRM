package vn.yourhrm.attendance.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code att.DaySwapChanged} (BR-ATT-004): a day swap of a legal entity was created or cancelled. The planned days of
 * its employees change on {@code offDate} and {@code workDate} ({@link WorkSchedules}); daily processing recomputes the
 * open days. Neither date may lie in a CLOSED / LOCKED period (refused), so no retro delta arises.
 *
 * <p>Not in event catalogue v1.1 (T&amp;A P2 proposal). No PII in the payload.
 *
 * @param change CREATED or CANCELLED
 */
public record DaySwapChanged(UUID tenantId, UUID legalEntityId, UUID daySwapId, String change, UUID locationId,
        String employeeCategoryCode, LocalDate offDate, LocalDate workDate) implements AttendanceEvent {

    public static final String TYPE = "att.DaySwapChanged";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "day_swap";
    }

    @Override
    public UUID aggregateId() {
        return daySwapId;
    }

    @Override
    public LocalDate effectiveDate() {
        return offDate.isBefore(workDate) ? offDate : workDate;
    }
}
