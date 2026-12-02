package vn.yourhrm.payroll.internal.domain.paygroup;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The standard-day method of a pay group (BR-PAY-009, US-PAY-020). Payroll is its single owner; it is published in the
 * pay calendar and T&amp;A computes {@code STD_DAYS} / {@code STD_HOURS} with it (BR-ATT-016, T&amp;A
 * {@code StandardDays}). Paid holidays count as paid days under every method (T&amp;A counts a scheduled working day
 * that is a public holiday with its day value).
 *
 * <ul>
 * <li>{@code FIXED_DAYS}: a fixed number of days per period (e.g. 26, 24, 22); needs a value.</li>
 * <li>{@code SCHEDULE_DAYS}: the working days of the employee's own work schedule in the period (from T&amp;A).</li>
 * <li>{@code CALENDAR_DAYS}: the calendar days of the period.</li>
 * <li>{@code FIXED_HOURS}: a fixed number of hours per period (hourly pay); needs a value.</li>
 * </ul>
 */
public enum StdDayMethod {
    FIXED_DAYS(true), SCHEDULE_DAYS(false), CALENDAR_DAYS(false), FIXED_HOURS(true);

    /** Upper bound of a fixed value (DDL {@code numeric(6,2)}; a month has at most 31 days or 744 hours). */
    private static final BigDecimal MAX_DAYS = new BigDecimal("31");
    private static final BigDecimal MAX_HOURS = new BigDecimal("744");

    private final boolean needsValue;

    StdDayMethod(boolean needsValue) {
        this.needsValue = needsValue;
    }

    public boolean needsValue() {
        return needsValue;
    }

    public static StdDayMethod parse(String raw) {
        String v = raw == null || raw.isBlank() ? null : raw.strip().toUpperCase(Locale.ROOT);
        for (StdDayMethod m : values()) {
            if (m.name().equals(v)) {
                return m;
            }
        }
        throw ApiException.unprocessable("invalid-std-day-method", "The standard-day method is one of "
                + Arrays.stream(values()).map(Enum::name).collect(Collectors.joining(", ")));
    }

    /**
     * The value checked against the method: required and in range for the FIXED_* methods (at most 2 decimals),
     * refused for the others (DDL {@code pay_group_std_value_ck}).
     */
    public BigDecimal value(BigDecimal raw) {
        if (!needsValue) {
            if (raw != null) {
                throw ApiException.unprocessable("std-day-value-not-allowed",
                        "A standard-day value is only given for FIXED_DAYS or FIXED_HOURS");
            }
            return null;
        }
        if (raw == null || raw.signum() <= 0) {
            throw ApiException.unprocessable("std-day-value-required",
                    name() + " needs a positive number of " + (this == FIXED_DAYS ? "days" : "hours"));
        }
        BigDecimal max = this == FIXED_DAYS ? MAX_DAYS : MAX_HOURS;
        if (raw.compareTo(max) > 0 || raw.stripTrailingZeros().scale() > 2) {
            throw ApiException.unprocessable("std-day-value-out-of-range", name() + " is at most " + max
                    + " with at most 2 decimals");
        }
        return raw.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }
}
