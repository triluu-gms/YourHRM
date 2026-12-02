package vn.yourhrm.payroll.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * {@code pay.PayCalendarPublished} (IF-PAY-P-05, BR-PAY-008/009, US-PAY-019/020): the periods of one calendar year of a
 * pay group, with the attendance and OT cut-offs, the T&amp;A close deadline (X-03), the approval deadline, the pay date
 * and the standard-day method T&amp;A computes {@code STD_DAYS} / {@code STD_HOURS} with (BR-ATT-016). Emitted on
 * every publication and republication (a changed group setting or method); consumers upsert by {@code payPeriodId}
 * and keep what they have already frozen. Carries no amounts.
 *
 * @param periods every period of the calendar, ordered by start; the method is per period because a method change
 *                (US-PAY-020) applies from a date and leaves earlier periods as they were
 */
public record PayCalendarPublished(UUID tenantId, UUID legalEntityId, UUID payGroupId, String payGroupCode,
        UUID calendarId, int calendarYear, List<Period> periods) implements PayrollEvent {

    public static final String TYPE = "pay.PayCalendarPublished";

    /**
     * One period; {@code periodEnd} and {@code otPeriodEnd} inclusive.
     *
     * @param stdDayValue days (FIXED_DAYS) or hours (FIXED_HOURS); null for SCHEDULE_DAYS / CALENDAR_DAYS
     */
    public record Period(UUID payPeriodId, LocalDate periodMonth, LocalDate periodStart, LocalDate periodEnd,
            LocalDate attendanceCutoffDate, LocalDate otPeriodStart, LocalDate otPeriodEnd,
            LocalDate attCloseDeadline, LocalDate approvalDeadline, LocalDate payDate, String stdDayMethod,
            BigDecimal stdDayValue, String status) {
    }

    public PayCalendarPublished {
        periods = periods.stream().sorted(Comparator.comparing(Period::periodStart)).toList();
    }

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "pay_group";
    }

    @Override
    public UUID aggregateId() {
        return payGroupId;
    }

    @Override
    public LocalDate effectiveDate() {
        return periods.isEmpty() ? LocalDate.of(calendarYear, 1, 1) : periods.getFirst().periodStart();
    }
}
