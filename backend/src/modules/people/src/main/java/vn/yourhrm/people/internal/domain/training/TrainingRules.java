package vn.yourhrm.people.internal.domain.training;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Pure rules of the training stream (BR-PPL-100..102).
 * <ul>
 *   <li>Commitment period: from the start for {@code months} months, the end inclusive (start + months - 1 day).</li>
 *   <li>Refund on early leave (Labour Code Art. 62 [verify-legal]): PRO_RATA = cost x days of the commitment not
 *       served / days of the commitment; FULL = the whole cost; nothing when the last day of employment is on or after
 *       the commitment end. Rounded half up to the currency's minor unit (VND: whole dong).</li>
 *   <li>Attendance %: attended hours / class hours, 2 decimals; a result defaults to PASS when the attendance reaches
 *       the class minimum.</li>
 *   <li>Compliance of a mandatory training on a date: COMPLIANT, EXPIRING (valid until within the alert window),
 *       EXPIRED, GRACE (never trained, still within the new-hire grace period) or MISSING.</li>
 * </ul>
 */
public final class TrainingRules {

    public enum Compliance {
        COMPLIANT, EXPIRING, EXPIRED, GRACE, MISSING
    }

    private TrainingRules() {
    }

    public static LocalDate commitmentEnd(LocalDate start, int months) {
        if (months <= 0) {
            throw new IllegalArgumentException("months > 0");
        }
        return start.plusMonths(months).minusDays(1);
    }

    /** Minor-unit digits of a currency (VND 0, otherwise 2). */
    public static int minorUnits(String currency) {
        return "VND".equals(currency) ? 0 : 2;
    }

    /**
     * The refund owed when the employment ends on {@code lastDay} (inclusive), or zero when the commitment was served.
     */
    public static BigDecimal refund(BigDecimal cost, String currency, LocalDate start, LocalDate end, LocalDate lastDay,
            String method) {
        if (!lastDay.isBefore(end)) {
            return BigDecimal.ZERO.setScale(minorUnits(currency));
        }
        if ("FULL".equals(method) || lastDay.isBefore(start)) {
            return cost.setScale(minorUnits(currency), RoundingMode.HALF_UP);
        }
        long total = ChronoUnit.DAYS.between(start, end) + 1;
        long notServed = ChronoUnit.DAYS.between(lastDay, end);
        return cost.multiply(BigDecimal.valueOf(notServed))
                .divide(BigDecimal.valueOf(total), minorUnits(currency), RoundingMode.HALF_UP);
    }

    public static BigDecimal attendancePct(BigDecimal attendedHours, BigDecimal totalHours) {
        if (attendedHours == null || totalHours == null || totalHours.signum() <= 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        return attendedHours.multiply(BigDecimal.valueOf(100)).divide(totalHours, 2, RoundingMode.HALF_UP)
                .min(BigDecimal.valueOf(100).setScale(2));
    }

    public static String defaultResult(BigDecimal attendancePct, BigDecimal minPct) {
        return attendancePct.compareTo(minPct) >= 0 ? "PASS" : "FAIL";
    }

    /** {@code validUntil} null with a completion = no expiry. */
    public static Compliance compliance(LocalDate asOf, LocalDate lastCompleted, LocalDate validUntil,
            LocalDate hireDate, int graceDays, int alertDays) {
        if (lastCompleted == null) {
            return hireDate != null && !asOf.isAfter(hireDate.plusDays(graceDays)) ? Compliance.GRACE
                    : Compliance.MISSING;
        }
        if (validUntil == null) {
            return Compliance.COMPLIANT;
        }
        if (validUntil.isBefore(asOf)) {
            return Compliance.EXPIRED;
        }
        return validUntil.isAfter(asOf.plusDays(alertDays)) ? Compliance.COMPLIANT : Compliance.EXPIRING;
    }
}
