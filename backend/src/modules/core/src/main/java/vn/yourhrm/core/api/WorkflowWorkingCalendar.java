package vn.yourhrm.core.api;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Consumer-declared SPI for the working calendar that workflow SLAs count on (C-14, BR-CORE-057): Time &amp;
 * Attendance is the single owner of holiday calendars and work patterns and implements it (ATT-P-16). Evaluated in the
 * current {@code TenantContext}.
 *
 * <p>Fallback {@link #MONDAY_TO_FRIDAY} when no implementation is deployed: Monday to Friday, no public holidays
 * [verify with BA: some employers also work Saturday mornings]. The working hours of a working day are fixed by Core
 * (08:00-12:00 and 13:00-17:00 Asia/Ho_Chi_Minh, {@code SlaCalendar}).
 */
// P2C Dev1: implemented by T&A (attendance.internal.application.holiday.WorkflowCalendarAdapter, holiday calendars)
public interface WorkflowWorkingCalendar {

    /** Is {@code date} a working day for a request of {@code legalEntityId} at {@code locationId} (both nullable)? */
    boolean isWorkingDay(UUID legalEntityId, UUID locationId, LocalDate date);

    WorkflowWorkingCalendar MONDAY_TO_FRIDAY = (le, location, date) ->
            date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY;
}
