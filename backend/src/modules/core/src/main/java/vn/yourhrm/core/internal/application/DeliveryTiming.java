package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * When an external-channel notification may leave (BR-CORE-073), in business time (Asia/Ho_Chi_Minh). Pure functions.
 */
final class DeliveryTiming {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    private DeliveryTiming() {
    }

    /** The next {@code digestTime} strictly after {@code from} (today's if still ahead, else tomorrow's). */
    static Instant nextDigest(Instant from, LocalTime digestTime) {
        LocalTime at = digestTime == null ? LocalTime.of(8, 0) : digestTime;
        ZonedDateTime local = from.atZone(VN);
        ZonedDateTime candidate = local.toLocalDate().atTime(at).atZone(VN);
        if (!candidate.isAfter(local)) {
            candidate = candidate.plusDays(1);
        }
        return candidate.toInstant();
    }

    /**
     * The end of the quiet window {@code [quietFrom, quietTo)} that contains {@code at}, or {@code null} when
     * {@code at} is outside it (or there are no quiet hours). A window may cross midnight (e.g. 22:00–07:00).
     */
    static Instant endOfQuietHours(Instant at, LocalTime quietFrom, LocalTime quietTo) {
        if (quietFrom == null || quietTo == null || quietFrom.equals(quietTo)) {
            return null;
        }
        ZonedDateTime local = at.atZone(VN);
        LocalTime t = local.toLocalTime();
        LocalDate day = local.toLocalDate();
        if (quietFrom.isBefore(quietTo)) {
            // same-day window, e.g. 12:00–13:30
            return !t.isBefore(quietFrom) && t.isBefore(quietTo) ? day.atTime(quietTo).atZone(VN).toInstant() : null;
        }
        // crosses midnight, e.g. 22:00–07:00
        if (!t.isBefore(quietFrom)) {
            return day.plusDays(1).atTime(quietTo).atZone(VN).toInstant();
        }
        if (t.isBefore(quietTo)) {
            return day.atTime(quietTo).atZone(VN).toInstant();
        }
        return null;
    }
}
