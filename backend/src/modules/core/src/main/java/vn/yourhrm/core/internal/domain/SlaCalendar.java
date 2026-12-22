package vn.yourhrm.core.internal.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.function.Predicate;

/**
 * Working-time arithmetic for workflow SLAs (BR-CORE-057): adds working hours to an instant on a calendar of working
 * days, with the working hours of a day fixed at 08:00-12:00 and 13:00-17:00 Asia/Ho_Chi_Minh (8 h). Pure.
 */
public final class SlaCalendar {

    public static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /** The working periods of a working day. */
    static final List<LocalTime[]> PERIODS = List.of(
            new LocalTime[] {LocalTime.of(8, 0), LocalTime.of(12, 0)},
            new LocalTime[] {LocalTime.of(13, 0), LocalTime.of(17, 0)});

    /** At most this many days are scanned (a calendar without working days would loop forever). */
    private static final int MAX_DAYS = 3660;

    private final Predicate<LocalDate> workingDay;

    public SlaCalendar(Predicate<LocalDate> workingDay) {
        this.workingDay = workingDay;
    }

    /** {@code start} plus {@code hours} working hours. */
    public Instant addWorkingHours(Instant start, int hours) {
        if (hours < 0) {
            throw new IllegalArgumentException("hours must be >= 0");
        }
        Duration left = Duration.ofHours(hours);
        ZonedDateTime t = start.atZone(ZONE);
        for (int d = 0; d < MAX_DAYS; d++) {
            LocalDate day = t.toLocalDate();
            if (workingDay.test(day)) {
                for (LocalTime[] p : PERIODS) {
                    ZonedDateTime from = day.atTime(p[0]).atZone(ZONE);
                    ZonedDateTime to = day.atTime(p[1]).atZone(ZONE);
                    if (!t.isBefore(to)) {
                        continue;
                    }
                    ZonedDateTime begin = t.isAfter(from) ? t : from;
                    Duration available = Duration.between(begin, to);
                    if (left.isZero()) {
                        return begin.toInstant();
                    }
                    if (available.compareTo(left) >= 0) {
                        return begin.plus(left).toInstant();
                    }
                    left = left.minus(available);
                    t = to;
                }
            }
            t = day.plusDays(1).atStartOfDay(ZONE);
        }
        throw new IllegalStateException("No working time within " + MAX_DAYS + " days");
    }

    /** Working hours between {@code from} and {@code to} (0 when {@code to} is not after {@code from}). */
    public double workingHoursBetween(Instant from, Instant to) {
        if (!to.isAfter(from)) {
            return 0;
        }
        Duration total = Duration.ZERO;
        ZonedDateTime t = from.atZone(ZONE);
        ZonedDateTime end = to.atZone(ZONE);
        for (int d = 0; d < MAX_DAYS && t.isBefore(end); d++) {
            LocalDate day = t.toLocalDate();
            if (workingDay.test(day)) {
                for (LocalTime[] p : PERIODS) {
                    ZonedDateTime a = max(day.atTime(p[0]).atZone(ZONE), t);
                    ZonedDateTime b = min(day.atTime(p[1]).atZone(ZONE), end);
                    if (b.isAfter(a)) {
                        total = total.plus(Duration.between(a, b));
                    }
                }
            }
            t = day.plusDays(1).atStartOfDay(ZONE);
        }
        return total.toMinutes() / 60.0;
    }

    private static ZonedDateTime max(ZonedDateTime a, ZonedDateTime b) {
        return a.isAfter(b) ? a : b;
    }

    private static ZonedDateTime min(ZonedDateTime a, ZonedDateTime b) {
        return a.isBefore(b) ? a : b;
    }
}
