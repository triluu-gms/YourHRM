package vn.yourhrm.attendance.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code att.PlannedDaysChanged} (BR-ATT-017/019): the planned shifts of one employment changed on
 * {@code [rangeFrom, rangeTo]} (inclusive) because a roster was published or cancelled, a published roster line was
 * changed, or a shift swap was approved. Read the new plan through {@link WorkSchedules}. Daily processing recomputes
 * the open days up to today. Changes are refused on days of CLOSED / LOCKED periods, so no retro delta arises.
 *
 * <p>Not in event catalogue v1.1 (T&amp;A P2 proposal). No PII in the payload.
 *
 * @param cause ROSTER_PUBLISHED, ROSTER_CANCELLED, ROSTER_LINE_CHANGED or SHIFT_SWAP
 * @param sourceId the roster or the shift swap request
 */
public record PlannedDaysChanged(UUID tenantId, UUID legalEntityId, UUID employmentId, String cause, UUID sourceId,
        LocalDate rangeFrom, LocalDate rangeTo) implements AttendanceEvent {

    public static final String TYPE = "att.PlannedDaysChanged";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "employment";
    }

    @Override
    public UUID aggregateId() {
        return employmentId;
    }

    @Override
    public LocalDate effectiveDate() {
        return rangeFrom;
    }
}
