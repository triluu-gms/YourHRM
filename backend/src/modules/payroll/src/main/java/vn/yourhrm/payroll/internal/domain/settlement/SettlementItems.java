package vn.yourhrm.payroll.internal.domain.settlement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Adjustment;

/**
 * The items of a leaver's final settlement (US-PAY-087, decision P14-04), pure. Computed at the calculation of the
 * FINAL_SETTLEMENT run: the leave payout (days owed by T&amp;A's leave settlement x the daily contractual salary), the
 * recovery of leave taken in advance, the notice compensation (employer short of notice) or penalty (employee short of
 * notice), the severance allowance (US-PAY-088). Entered by hand: training refund, damage compensation and other
 * items. Loans and advances are recovered in full by the deduction step on exit (BR-PAY-091, {@code settleOnExit}).
 * Every item is paid as a kernel adjustment ({@code SETTLEMENT:<source>}), so PIT and the net follow the run.
 * {@code [verify-legal]}: the daily rate (contractual monthly salary / standard days of the month), the notice amounts
 * (days short x daily rate, Labour Code art. 40/41) and the leave recovery.
 */
public final class SettlementItems {

    /** Codes of the computed items. */
    public static final String LEAVE_PAYOUT = "LEAVE_PAYOUT";
    public static final String LEAVE_RECOVERY = "LEAVE_RECOVERY";
    public static final String NOTICE_PAY = "NOTICE_PAY";
    public static final String NOTICE_PENALTY = "NOTICE_PENALTY";
    public static final String SEVERANCE_PAY = "SEVERANCE_PAY";
    public static final String JOB_LOSS_PAY = "JOB_LOSS_PAY";

    /** Codes a user may enter, by line kind. */
    public static final Map<String, String> MANUAL = manual();

    /** Every item code by component type (the run seeds them as system components). */
    public static final Map<String, String> COMPONENTS = components();

    private SettlementItems() {
    }

    /**
     * An item.
     *
     * @param taxable the PIT-taxable part of an earning (null = all)
     * @param source  MANUAL, LEAVE, NOTICE or SEVERANCE
     */
    public record Item(String code, String kind, BigDecimal amount, BigDecimal taxable, String source, String note) {
    }

    /**
     * The computed items.
     *
     * @param monthlyBase     the contractual monthly salary at the termination
     * @param stdDays         the standard days of the termination month
     * @param encashDays      leave days owed to the employee
     * @param recoverDays     leave days taken in advance
     * @param initiatedBy     EMPLOYEE or EMPLOYER (the side that ended the contract)
     * @param shortfallDays   days of notice not given
     * @param severanceAmount the severance allowance (US-PAY-088), null when none
     */
    public static List<Item> computed(BigDecimal monthlyBase, BigDecimal stdDays, BigDecimal encashDays,
            BigDecimal recoverDays, String initiatedBy, Integer shortfallDays, BigDecimal severanceAmount) {
        return computed(monthlyBase, stdDays, encashDays, recoverDays, initiatedBy, shortfallDays, severanceAmount,
                "SEVERANCE");
    }

    /** The computed items; {@code severanceKind} JOB_LOSS pays the job-loss allowance (art. 47) instead. */
    public static List<Item> computed(BigDecimal monthlyBase, BigDecimal stdDays, BigDecimal encashDays,
            BigDecimal recoverDays, String initiatedBy, Integer shortfallDays, BigDecimal severanceAmount,
            String severanceKind) {
        List<Item> out = new ArrayList<>();
        BigDecimal daily = monthlyBase == null || stdDays == null || stdDays.signum() <= 0 ? BigDecimal.ZERO
                : monthlyBase.divide(stdDays, 6, RoundingMode.HALF_UP);
        if (encashDays != null && encashDays.signum() > 0) {
            out.add(new Item(LEAVE_PAYOUT, "EARNING", money(daily.multiply(encashDays)), null, "LEAVE",
                    encashDays.stripTrailingZeros().toPlainString() + " ngày phép chưa nghỉ"));
        }
        if (recoverDays != null && recoverDays.signum() > 0) {
            out.add(new Item(LEAVE_RECOVERY, "DEDUCTION", money(daily.multiply(recoverDays)), null, "LEAVE",
                    recoverDays.stripTrailingZeros().toPlainString() + " ngày phép nghỉ trước"));
        }
        if (shortfallDays != null && shortfallDays > 0) {
            BigDecimal amount = money(daily.multiply(BigDecimal.valueOf(shortfallDays)));
            if ("EMPLOYER".equals(initiatedBy)) {
                out.add(new Item(NOTICE_PAY, "EARNING", amount, null, "NOTICE", shortfallDays
                        + " ngày báo trước còn thiếu"));
            } else if ("EMPLOYEE".equals(initiatedBy)) {
                out.add(new Item(NOTICE_PENALTY, "DEDUCTION", amount, null, "NOTICE", shortfallDays
                        + " ngày báo trước còn thiếu"));
            }
        }
        if (severanceAmount != null && severanceAmount.signum() > 0) {
            out.add(severance(severanceKind, severanceAmount, severanceAmount));
        }
        return out;
    }

    /**
     * The severance (or, {@code kind} JOB_LOSS, job-loss) allowance item paying {@code paid}: the statutory amount is
     * not taxable income, what is paid above it is (TT 111/2013 art. 2.2.đ) [verify-legal]. The settlement run pays
     * the statutory amount ({@code paid = statutory}); an amount agreed above it is entered as a taxable item.
     */
    public static Item severance(String kind, BigDecimal statutory, BigDecimal paid) {
        boolean jobLoss = "JOB_LOSS".equals(kind);
        BigDecimal taxable = paid.subtract(statutory == null ? BigDecimal.ZERO : statutory).max(BigDecimal.ZERO);
        return new Item(jobLoss ? JOB_LOSS_PAY : SEVERANCE_PAY, "EARNING", paid,
                taxable.signum() == 0 ? BigDecimal.ZERO : taxable, "SEVERANCE",
                jobLoss ? "Trợ cấp mất việc làm" : "Trợ cấp thôi việc");
    }

    /** The kernel adjustments of the items, dated by the termination month. */
    public static List<Adjustment> adjustments(List<Item> items, LocalDate from, LocalDate to) {
        return items.stream().filter(i -> i.amount() != null && i.amount().signum() != 0)
                .map(i -> new Adjustment(i.code(), name(i), i.kind(), "SETTLEMENT:" + i.source(), from, to,
                        i.amount(), i.taxable(), null))
                .toList();
    }

    private static String name(Item i) {
        return i.note() == null || i.note().isBlank() ? i.code() : i.code() + " (" + i.note() + ")";
    }

    private static BigDecimal money(BigDecimal v) {
        return v.setScale(0, RoundingMode.HALF_UP);
    }

    private static Map<String, String> manual() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("TRAINING_REFUND", "DEDUCTION");
        m.put("SETTLEMENT_DAMAGE", "DEDUCTION");
        m.put("SETTLEMENT_OTHER_DEDUCTION", "DEDUCTION");
        m.put("SETTLEMENT_OTHER_EARNING", "EARNING");
        return Map.copyOf(m);
    }

    private static Map<String, String> components() {
        Map<String, String> m = new LinkedHashMap<>(manual());
        m.put(LEAVE_PAYOUT, "EARNING");
        m.put(NOTICE_PAY, "EARNING");
        m.put(SEVERANCE_PAY, "EARNING");
        m.put(JOB_LOSS_PAY, "EARNING");
        m.put(LEAVE_RECOVERY, "DEDUCTION");
        m.put(NOTICE_PENALTY, "DEDUCTION");
        return Map.copyOf(m);
    }
}
