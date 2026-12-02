package vn.yourhrm.payroll.internal.domain.paygroup;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The checked settings of a pay group (BR-PAY-008, US-PAY-018), one value per {@code pay.pay_group} column. A pay group
 * belongs to exactly one legal entity (BR-PAY-081).
 *
 * @param periodStartDay     first day of a period: 1 = calendar month; 26 = periods 26..25, the period labelled month M
 *                           running from day 26 of M-1 to day 25 of M
 * @param attendanceCutoffDay day of month of the attendance cut-off; null = the period end
 * @param otCutoffDay        optional separate OT cut-off day; null = the attendance period
 * @param payDay             day of month of the pay date (clamped to the month's length)
 * @param payDayMonthOffset  0 = pay in the month the period ends, 1 = in the following month
 * @param attCloseOffsetWd   T&amp;A close deadline = period end + N working days (X-03, gap §7.3)
 * @param approvalOffsetWd   approval deadline = period end + N working days; greater than {@code attCloseOffsetWd}
 * @param payerBankAccountId the payer account, a {@code core.legal_entity_bank_account} of the legal entity (soft)
 * @param approvalFlowCode   the Core workflow definition (process type {@code pay.RUN_APPROVAL}) the runs of the
 *                           group go through, by its code as Core keeps it (case-sensitive)
 */
public record PayGroupSpec(String code, String nameVi, String nameEn, UUID legalEntityId, String frequency,
        int periodStartDay, Integer attendanceCutoffDay, Integer otCutoffDay, int payDay, int payDayMonthOffset,
        int attCloseOffsetWd, int approvalOffsetWd, StdDayMethod stdDayMethod, BigDecimal stdDayValue,
        UUID payerBankAccountId, String approvalFlowCode, String payslipTemplateCode, boolean confidential) {

    /** Same pattern as the component codes. */
    static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,39}$");

    public static final int MAX_NAME = 200;

    /** Phase 1 runs monthly only; SEMI_MONTHLY is BR-PAY-008 'C', Phase 2 (mvp-scope A2). */
    public static final String MONTHLY = "MONTHLY";

    /** At most this many working days between the period end and a deadline. */
    static final int MAX_OFFSET_WD = 30;

    /** The raw settings as entered; {@code null} takes the DDL default where there is one. */
    public record Input(String code, String nameVi, String nameEn, UUID legalEntityId, String frequency,
            Integer periodStartDay, Integer attendanceCutoffDay, Integer otCutoffDay, Integer payDay,
            Integer payDayMonthOffset, Integer attCloseOffsetWd, Integer approvalOffsetWd, String stdDayMethod,
            BigDecimal stdDayValue, UUID payerBankAccountId, String approvalFlowCode, String payslipTemplateCode,
            Boolean confidential) {
    }

    /** Checks every value (422 problems) and applies the defaults. */
    public static PayGroupSpec of(Input in) {
        String code = upper(in.code());
        if (code == null || !CODE.matcher(code).matches()) {
            throw invalid("invalid-pay-group-code", "The pay group code is 2-40 upper-case letters, digits or '_',"
                    + " starting with a letter (e.g. VP_HN, NHA_MAY)");
        }
        String nameVi = text(in.nameVi());
        if (nameVi == null) {
            throw invalid("name-required", "The Vietnamese name is required");
        }
        String nameEn = text(in.nameEn());
        if (nameVi.length() > MAX_NAME || (nameEn != null && nameEn.length() > MAX_NAME)) {
            throw invalid("name-too-long", "A name has at most " + MAX_NAME + " characters");
        }
        if (in.legalEntityId() == null) {
            throw invalid("legal-entity-required", "A pay group belongs to one legal entity");
        }
        String frequency = in.frequency() == null ? MONTHLY : upper(in.frequency());
        if (!MONTHLY.equals(frequency)) {
            throw invalid("frequency-not-supported", "Only MONTHLY pay groups are supported (semi-monthly is"
                    + " Phase 2)");
        }
        int startDay = orDefault(in.periodStartDay(), 1);
        if (startDay < 1 || startDay > 28) {
            throw invalid("invalid-period-start-day", "The period start day is 1-28 (1 = calendar month)");
        }
        Integer attCut = day(in.attendanceCutoffDay(), "invalid-attendance-cutoff-day", "attendance cut-off day");
        Integer otCut = day(in.otCutoffDay(), "invalid-ot-cutoff-day", "OT cut-off day");
        if (in.payDay() == null) {
            throw invalid("pay-day-required", "The pay day (day of month) is required");
        }
        int payDay = in.payDay();
        if (payDay < 1 || payDay > 31) {
            throw invalid("invalid-pay-day", "The pay day is 1-31 (clamped to the month's last day)");
        }
        int offset = orDefault(in.payDayMonthOffset(), 1);
        if (offset != 0 && offset != 1) {
            throw invalid("invalid-pay-day-month-offset", "The pay date is in the month the period ends (0) or"
                    + " in the following month (1)");
        }
        int attClose = orDefault(in.attCloseOffsetWd(), 2);
        int approval = orDefault(in.approvalOffsetWd(), 5);
        if (attClose < 0 || attClose > MAX_OFFSET_WD || approval > MAX_OFFSET_WD) {
            throw invalid("invalid-deadline-offset", "Deadline offsets are 0-" + MAX_OFFSET_WD + " working days");
        }
        if (approval <= attClose) {
            throw invalid("approval-before-attendance-close", "The approval deadline must come after the T&A close"
                    + " deadline (approval offset > attendance close offset)");
        }
        StdDayMethod method = in.stdDayMethod() == null ? StdDayMethod.FIXED_DAYS
                : StdDayMethod.parse(in.stdDayMethod());
        BigDecimal value = method.value(in.stdDayValue());
        String flow = text(in.approvalFlowCode());
        if (flow != null && (flow.length() > 80 || flow.chars().anyMatch(Character::isWhitespace))) {
            throw invalid("invalid-approval-flow-code", "The approval flow code is at most 80 characters, no spaces");
        }
        String template = upperCode(in.payslipTemplateCode(), "invalid-payslip-template-code", "payslip template");
        return new PayGroupSpec(code, nameVi, nameEn, in.legalEntityId(), frequency, startDay, attCut, otCut, payDay,
                offset, attClose, approval, method, value, in.payerBankAccountId(), flow, template,
                Boolean.TRUE.equals(in.confidential()));
    }

    /**
     * The settings that shape the periods themselves: once a calendar is published they cannot change, or published
     * periods would overlap or leave gaps (409 {@code pay-group-structure-locked}).
     */
    public boolean sameStructure(PayGroupSpec other) {
        return legalEntityId.equals(other.legalEntityId) && frequency.equals(other.frequency)
                && periodStartDay == other.periodStartDay;
    }

    private static Integer day(Integer raw, String code, String what) {
        if (raw != null && (raw < 1 || raw > 31)) {
            throw invalid(code, "The " + what + " is 1-31");
        }
        return raw;
    }

    private static String upperCode(String raw, String code, String what) {
        String c = upper(raw);
        if (c != null && !c.matches("^[A-Z][A-Z0-9_.-]{0,79}$")) {
            throw invalid(code, "The " + what + " code is upper-case letters, digits, '_', '.' or '-'");
        }
        return c;
    }

    private static int orDefault(Integer v, int dflt) {
        return v == null ? dflt : v;
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static String text(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static ApiException invalid(String code, String message) {
        return ApiException.unprocessable(code, message);
    }
}
