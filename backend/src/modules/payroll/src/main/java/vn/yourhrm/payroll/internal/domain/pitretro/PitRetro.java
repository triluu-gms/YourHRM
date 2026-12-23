package vn.yourhrm.payroll.internal.domain.pitretro;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Adjustment;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.calc.PitTax;

/**
 * PIT of retro pay recalculated in its origin month (BR-PAY-064, option ORIGIN_MONTH; {@code [verify-legal]}). The
 * default (PAYMENT_MONTH, Phase 1) taxes retro pay with the month it is paid in and changes nothing here.
 *
 * <p>With ORIGIN_MONTH, the taxable part of the retro earnings of one origin month is taken out of the paying run's
 * PIT base by an information-only offset line ({@link #BASE_OFFSET}: amount 0, taxable = minus the taxable delta; the
 * earnings lines keep their taxable part so a later retro of the same month compares correctly), and the origin
 * month's tax is recalculated with the origin month's own legal values: the month's frozen PIT base (plus the retro
 * deltas already taxed this way) with and without the new delta. The difference is withheld (positive) or refunded
 * (negative) by the paying run as {@link #PIT_RETRO}, a deduction outside the payment month's PIT, to be declared on a
 * supplementary 05/KK-TNCN of the origin period. Retro employee insurance stays deducted in the payment month (open
 * question for BA). Pure and deterministic.
 */
public final class PitRetro {

    /** Deduction line: the origin-month PIT difference withheld / refunded by the paying run. */
    public static final String PIT_RETRO = "PIT_RETRO";
    /** Earning line of amount 0 that takes the retro taxable delta out of the payment month's PIT base. */
    public static final String BASE_OFFSET = "PIT_RETRO_BASE";
    /** System component types of the two lines (seeded with the kernel's own components). */
    public static final Map<String, String> COMPONENTS = Map.of(PIT_RETRO, "DEDUCTION", BASE_OFFSET, "EARNING");

    private static final DateTimeFormatter SHOWN = DateTimeFormatter.ofPattern("MM/yyyy");

    /**
     * The origin month's PIT base as frozen (all its runs and opening balances at the legal entity) plus the retro
     * deltas already taxed in that month.
     */
    public record Base(boolean resident, boolean family, int dependants, BigDecimal taxable, BigDecimal insurance,
            BigDecimal otherDeductions) {
    }

    /** The recalculation of one origin month. */
    public record Result(BigDecimal taxableDelta, BigDecimal originalTax, BigDecimal recalculatedTax,
            BigDecimal taxDelta, List<Adjustment> adjustments) {
    }

    private PitRetro() {
    }

    /** The taxable delta of the retro adjustments of one origin month (EARNING / ALLOWANCE). */
    public static BigDecimal taxableDelta(List<Adjustment> adjustments) {
        BigDecimal t = BigDecimal.ZERO;
        for (Adjustment a : adjustments) {
            if ("EARNING".equals(a.kind()) || "ALLOWANCE".equals(a.kind())) {
                t = t.add(a.taxable() != null ? a.taxable() : a.amount());
            }
        }
        return t;
    }

    /**
     * @param originMonth any day of the origin month (legal values as of its last day)
     * @param from        first day of the origin period (line dates)
     * @param to          last day of the origin period
     */
    public static Result recalculate(List<Adjustment> adjustments, Base base, LegalSource legal,
            LocalDate originMonth, LocalDate from, LocalDate to) {
        BigDecimal delta = taxableDelta(adjustments);
        LocalDate asOf = originMonth.withDayOfMonth(1).plusMonths(1).minusDays(1);
        BigDecimal before = tax(base, base.taxable(), legal, asOf);
        BigDecimal after = tax(base, base.taxable().add(delta), legal, asOf);
        BigDecimal taxDelta = after.subtract(before);
        List<Adjustment> out = new ArrayList<>(adjustments);
        String detail = "RETRO:" + originMonth.toString().substring(0, 7);
        String shown = SHOWN.format(originMonth);
        if (delta.signum() != 0) {
            out.add(new Adjustment(BASE_OFFSET, "Thu nhập truy lĩnh tính thuế theo tháng " + shown, "EARNING",
                    detail, from, to, BigDecimal.ZERO, delta.negate(), BigDecimal.ZERO));
        }
        if (taxDelta.signum() != 0) {
            out.add(new Adjustment(PIT_RETRO, "Thuế TNCN truy lĩnh tháng " + shown, "DEDUCTION", detail, from, to,
                    taxDelta, null, null));
        }
        return new Result(delta, before, after, taxDelta, List.copyOf(out));
    }

    private static BigDecimal tax(Base b, BigDecimal taxable, LegalSource legal, LocalDate asOf) {
        BigDecimal t = taxable.max(BigDecimal.ZERO);
        return b.resident()
                ? PitTax.residentMonth(t, b.insurance(), b.otherDeductions(), b.family(), b.dependants(), legal, asOf)
                        .tax()
                : PitTax.nonResidentMonth(t, legal, asOf).tax();
    }
}
