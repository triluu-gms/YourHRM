package vn.yourhrm.attendance.internal.application.holiday;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.HolidayCalendars;
import vn.yourhrm.core.api.WorkflowWorkingCalendar;

/**
 * C-14 / ATT-P-16 for Core's workflow SLAs (BR-CORE-057; P2C Dev1, P2C-INTEGRATE): a working day is Monday to Friday
 * (CORE-P2-09: Core's default week until tenants configure an SLA week) that is not a holiday of the calendar
 * resolved for the request's legal entity / location (T&amp;A is the single owner of holiday calendars, R2-02 §5 #2).
 * Without a legal entity, or with no calendar assigned, only the weekday rule applies. Always on (R2-18): it does not
 * depend on a T&amp;A subscription. Day swaps of a legal entity (BR-ATT-004) are not applied yet.
 */
@Component
class WorkflowCalendarAdapter implements WorkflowWorkingCalendar {

    private final HolidayCalendars holidays;

    WorkflowCalendarAdapter(HolidayCalendars holidays) {
        this.holidays = holidays;
    }

    @Override
    public boolean isWorkingDay(UUID legalEntityId, UUID locationId, LocalDate date) {
        if (!MONDAY_TO_FRIDAY.isWorkingDay(legalEntityId, locationId, date)) {
            return false;
        }
        return legalEntityId == null || !holidays.isHoliday(legalEntityId, locationId, date);
    }
}
