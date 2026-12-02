package vn.yourhrm.payroll.internal.application.paygroup;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.HolidayCalendars;
import vn.yourhrm.payroll.internal.domain.paygroup.PayCalendarPlanner.WorkingDays;

/**
 * The working days the pay calendar deadlines are counted in (X-03: T&amp;A close = period end + N working days):
 * Monday to Friday, except the holidays of the legal entity's resolved holiday calendar (T&amp;A is its single owner,
 * read through {@link HolidayCalendars}, always on). Holidays for foreign employees only do not count. Saturdays are not
 * working days for these back-office deadlines, whatever the employees' own schedules (decision P7-01). A legal entity
 * without a holiday calendar counts Monday to Friday only; the calendar preview warns about it.
 */
@Component
public class LegalEntityWorkingDays {

    private final HolidayCalendars holidays;

    LegalEntityWorkingDays(HolidayCalendars holidays) {
        this.holidays = holidays;
    }

    /** The working days of {@code legalEntityId}, with the holidays of {@code [from, to]} read once. */
    public WorkingDays between(UUID legalEntityId, LocalDate from, LocalDate to) {
        Set<LocalDate> off = new HashSet<>();
        LocalDate chunkFrom = from;
        while (!chunkFrom.isAfter(to)) {
            LocalDate chunkTo = chunkFrom.plusDays(HolidayCalendars.MAX_RANGE_DAYS - 1L);
            if (chunkTo.isAfter(to)) {
                chunkTo = to;
            }
            holidays.holidays(legalEntityId, null, chunkFrom, chunkTo, null).stream()
                    .filter(h -> !h.foreignersOnly()).forEach(h -> off.add(h.date()));
            chunkFrom = chunkTo.plusDays(1);
        }
        return d -> {
            if (d.isBefore(from) || d.isAfter(to)) {
                throw new IllegalArgumentException(d + " is outside the loaded range " + from + " - " + to);
            }
            DayOfWeek w = d.getDayOfWeek();
            return w != DayOfWeek.SATURDAY && w != DayOfWeek.SUNDAY && !off.contains(d);
        };
    }

    /** Whether the legal entity has a holiday calendar in force on the first and the last day of {@code year}. */
    boolean hasHolidayCalendar(UUID legalEntityId, int year) {
        return holidays.calendarFor(legalEntityId, null, LocalDate.of(year, 1, 1)).isPresent()
                && holidays.calendarFor(legalEntityId, null, LocalDate.of(year, 12, 31)).isPresent();
    }

    /** Enough days around a calendar year for every boundary, deadline and pay date of its periods. */
    WorkingDays forYear(UUID legalEntityId, int year) {
        return between(legalEntityId, LocalDate.of(year - 1, 11, 1), LocalDate.of(year + 1, 4, 30));
    }
}
