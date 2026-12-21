package vn.yourhrm.saas.internal.domain.reporting;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.Set;

/**
 * When a scheduled report runs next (BR-SAAS-048): DAILY at {@code runTime}, WEEKLY on an ISO day of week (1 =
 * Monday), MONTHLY on a day 1..28 (so every month has it), always in Vietnam time ({@code Asia/Ho_Chi_Minh}, no DST).
 */
public final class ReportScheduleCalendar {

    public static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    /** Event-driven: run when payroll of the schedule's legal entity is closed (D-dev2-16); no time slot. */
    public static final String ON_PAYROLL_CLOSE = "ON_PAYROLL_CLOSE";

    public static final Set<String> FREQUENCIES = Set.of("DAILY", "WEEKLY", "MONTHLY", ON_PAYROLL_CLOSE);

    /** True for the schedules with a time slot (DAILY / WEEKLY / MONTHLY). */
    public static boolean timed(String frequency) {
        return !ON_PAYROLL_CLOSE.equals(frequency);
    }

    private ReportScheduleCalendar() {
    }

    /** The first run strictly after {@code after}; null for an event-driven schedule. */
    public static Instant next(String frequency, Integer dayOfWeek, Integer dayOfMonth, LocalTime runTime,
            Instant after) {
        if (!timed(frequency)) {
            return null;
        }
        ZonedDateTime now = after.atZone(VIETNAM);
        LocalDate day = now.toLocalDate();
        for (int i = 0; i < 2; i++) {
            ZonedDateTime candidate = switch (frequency) {
                case "DAILY" -> day.atTime(runTime).atZone(VIETNAM);
                case "WEEKLY" -> day.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(dayOfWeek))).atTime(runTime)
                        .atZone(VIETNAM);
                case "MONTHLY" -> monthly(day, dayOfMonth).atTime(runTime).atZone(VIETNAM);
                default -> throw new IllegalArgumentException("frequency " + frequency);
            };
            if (candidate.isAfter(now)) {
                return candidate.toInstant();
            }
            day = switch (frequency) {
                case "DAILY" -> day.plusDays(1);
                case "WEEKLY" -> day.plusDays(1);
                default -> day.withDayOfMonth(1).plusMonths(1);
            };
        }
        // the second candidate is always in the future
        throw new IllegalStateException("no next run");
    }

    private static LocalDate monthly(LocalDate day, int dayOfMonth) {
        LocalDate inMonth = day.withDayOfMonth(dayOfMonth);
        return inMonth.isBefore(day) ? inMonth.plusMonths(1) : inMonth;
    }
}
