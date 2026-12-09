package vn.yourhrm.saas.internal.domain.ops;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Release-notice rules (US-SAAS-073, NFR-SAAS-015, NFR-SAAS-001), in Vietnam time:
 * <ul>
 *   <li>a notice is published at least {@code minWorkingDays} (3) working days ahead: the Monday–Friday dates after the
 *       publication date up to and including the start date (public holidays are not deducted yet);</li>
 *   <li>a maintenance window should lie within 22:00–05:00 ({@code OUTSIDE_QUIET_HOURS}) and not touch the payroll
 *       days 25..5 of a month ({@code PAYROLL_PERIOD}).</li>
 * </ul>
 */
public final class NoticeRules {

    public static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    public static final String OUTSIDE_QUIET_HOURS = "OUTSIDE_QUIET_HOURS";
    public static final String PAYROLL_PERIOD = "PAYROLL_PERIOD";

    private static final LocalTime QUIET_START = LocalTime.of(22, 0);
    private static final LocalTime QUIET_END = LocalTime.of(5, 0);

    private NoticeRules() {
    }

    /** Working days (Mon–Fri) after {@code published}'s date, up to and including {@code startsAt}'s date. */
    public static int workingDaysAhead(Instant published, Instant startsAt) {
        LocalDate from = published.atZone(VN).toLocalDate();
        LocalDate to = startsAt.atZone(VN).toLocalDate();
        int n = 0;
        for (LocalDate d = from.plusDays(1); !d.isAfter(to); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                n++;
            }
        }
        return n;
    }

    /** Warnings of a maintenance window [start, end). */
    public static List<String> maintenanceWarnings(Instant start, Instant end) {
        List<String> out = new ArrayList<>();
        ZonedDateTime s = start.atZone(VN);
        ZonedDateTime e = end.atZone(VN);
        // inside the quiet hours = the whole window lies in one 22:00 -> 05:00 night
        ZonedDateTime nightStart = s.toLocalTime().isBefore(QUIET_END)
                ? s.toLocalDate().minusDays(1).atTime(QUIET_START).atZone(VN)
                : s.toLocalDate().atTime(QUIET_START).atZone(VN);
        ZonedDateTime nightEnd = nightStart.toLocalDate().plusDays(1).atTime(QUIET_END).atZone(VN);
        if (s.isBefore(nightStart) || e.isAfter(nightEnd)) {
            out.add(OUTSIDE_QUIET_HOURS);
        }
        for (LocalDate d = s.toLocalDate(); !d.isAfter(e.minusNanos(1).toLocalDate()); d = d.plusDays(1)) {
            if (d.getDayOfMonth() >= 25 || d.getDayOfMonth() <= 5) {
                out.add(PAYROLL_PERIOD);
                break;
            }
        }
        return out;
    }
}
