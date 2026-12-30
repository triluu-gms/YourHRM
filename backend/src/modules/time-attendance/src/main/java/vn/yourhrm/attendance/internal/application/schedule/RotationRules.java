package vn.yourhrm.attendance.internal.application.schedule;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks of a rotating cycle (BR-ATT-011 P2, VN-05 {@code [verify-legal]}). The cycle repeats, so every check wraps
 * around its end: a stretch that starts near the end of the cycle continues at its start.
 */
final class RotationRules {

    /** Rest days per 30 days that the monthly-average variant of VN-05 asks for ({@code [verify-legal]}). */
    static final int MONTHLY_REST_DAYS = 4;

    private RotationRules() {
    }

    /**
     * Problems of the rest days of a cycle ({@code kinds} WORK / REST / OFF per day): none at all is refused; a 7-day
     * stretch without a REST day and an average below {@link #MONTHLY_REST_DAYS} per 30 days are warnings.
     */
    static List<String> restProblems(List<String> kinds) {
        int n = kinds.size();
        long rest = kinds.stream().filter("REST"::equals).count();
        if (rest == 0) {
            throw ScheduleInputs.invalid("weekly-rest-required", "A rotating cycle needs at least one REST day, VN-05");
        }
        List<String> out = new ArrayList<>();
        for (int start = 0; start < n; start++) {
            boolean any = false;
            for (int k = 0; k < 7 && !any; k++) {
                any = "REST".equals(kinds.get((start + k) % n));
            }
            if (!any) {
                out.add("weekly-rest-gap: the 7 days from cycle day " + start + " have no REST day; only allowed when"
                        + " the rest averages " + MONTHLY_REST_DAYS + " days a month [verify-legal]");
                break;
            }
        }
        if (rest * 30 < (long) MONTHLY_REST_DAYS * n) {
            out.add("monthly-rest-below-average: " + rest + " REST day(s) in " + n + " days is below "
                    + MONTHLY_REST_DAYS + " per 30 days [verify-legal]");
        }
        return out;
    }

    /** Hours of every 7-day stretch of the cycle, starting at each cycle day (wrapping). */
    static List<BigDecimal> rollingWeekHours(List<BigDecimal> dayHours) {
        int n = dayHours.size();
        List<BigDecimal> out = new ArrayList<>();
        for (int start = 0; start < n; start++) {
            BigDecimal sum = BigDecimal.ZERO;
            for (int k = 0; k < 7; k++) {
                sum = sum.add(dayHours.get((start + k) % n));
            }
            out.add(sum);
        }
        return out;
    }
}
