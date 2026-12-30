package vn.yourhrm.payroll.internal.domain.calc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Deduction;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Line;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Recovery;

/**
 * The deduction step of the gross-to-net (US-PAY-089, US-PAY-091/092; BR-PAY-091..093), after PIT and the deduction
 * components: loans, advances and deduction orders are recovered from what is left of the net pay, in the tenant's
 * priority order (statutory → court → damage compensation → advance → loan → other by default), each as far as the
 * net allows. Damage compensation is capped at {@code DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT} (and the order's own
 * cap, the lower one) of the net after SI and PIT, shared by every damage order of the period. The net never goes
 * below zero through this step. When the employment ends in the period and a damage compensation keeps a balance
 * after the step, a WARNING {@code damage-compensation-open-on-exit} is raised (PAY-P2C-09). Deterministic: integer
 * VND amounts, a stable order, no clock.
 */
final class DeductionStep {

    static final String DAMAGE = "DAMAGE_COMPENSATION";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** Lines added, recoveries and exceptions of the step. */
    record Outcome(List<Line> lines, List<Recovery> recoveries, List<CalcResult.Exception> exceptions) {
    }

    private DeductionStep() {
    }

    /**
     * @param netAfterSiPit gross - employee insurance - PIT (the base of percentages and of the damage cap)
     * @param available     the net before this step (after the deduction components), floored at 0
     */
    static Outcome apply(CalcInput in, LegalReader legal, BigDecimal netAfterSiPit, BigDecimal available,
            LocalDate first, LocalDate last) {
        List<Deduction> ds = new ArrayList<>(in.deductions());
        if (ds.isEmpty()) {
            return new Outcome(List.of(), List.of(), List.of());
        }
        List<String> order = in.settings().deductionOrder();
        ds.sort(Comparator.<Deduction>comparingInt(d -> rank(order, d.orderType()))
                .thenComparingInt(Deduction::priority).thenComparing(Deduction::ref));
        LocalDate end = in.employee().endDate();
        boolean exit = end != null && !end.isAfter(in.period().end());
        BigDecimal base = netAfterSiPit.max(BigDecimal.ZERO);
        BigDecimal left = available.max(BigDecimal.ZERO);
        BigDecimal damageCap = null;
        BigDecimal damageTaken = BigDecimal.ZERO;
        List<Line> lines = new ArrayList<>();
        List<Recovery> out = new ArrayList<>();
        List<CalcResult.Exception> ex = new ArrayList<>();
        for (Deduction d : ds) {
            BigDecimal due = due(d, base, exit);
            if (due.signum() <= 0) {
                continue;
            }
            BigDecimal take = due.min(left);
            String reason = take.compareTo(due) < 0 ? "NET_INSUFFICIENT" : null;
            if (DAMAGE.equals(d.orderType())) {
                if (damageCap == null) {
                    BigDecimal pct = legal.decimal(PayrollLegalKeys.DEDUCTION_DAMAGE_CAP_PCT, last);
                    damageCap = percent(base, pct);
                }
                BigDecimal cap = damageCap.subtract(damageTaken);
                if (d.capPct() != null) {
                    cap = cap.min(percent(base, d.capPct()));
                }
                cap = cap.max(BigDecimal.ZERO);
                if (take.compareTo(cap) > 0) {
                    take = cap;
                    reason = "CAP";
                }
                damageTaken = damageTaken.add(take);
            } else if (d.capPct() != null) {
                BigDecimal cap = percent(base, d.capPct());
                if (take.compareTo(cap) > 0) {
                    take = cap;
                    reason = "CAP";
                }
            }
            left = left.subtract(take);
            BigDecimal carried = due.subtract(take);
            if (take.signum() > 0) {
                lines.add(new Line(d.componentCode(), d.name() == null ? d.componentCode() : d.name(), "DEDUCTION",
                        d.orderType(), first, last, null, null, take, take, null, null));
            }
            out.add(new Recovery(d.ref(), d.source(), d.orderType(), d.componentCode(), due, take, carried,
                    carried.signum() > 0 ? reason : null));
            if (exit && DAMAGE.equals(d.orderType()) && d.remaining() != null
                    && d.remaining().subtract(take).signum() > 0) {
                // PAY-P2C-09: the employment ends with damage compensation still owed; C&B settles it by hand
                ex.add(new CalcResult.Exception("damage-compensation-open-on-exit", "WARNING", "DAMAGE_COMPENSATION "
                        + d.ref() + " is not fully recovered by the final pay; the order keeps the balance"));
            }
            if (carried.signum() > 0) {
                // no amount in the message (exceptions are shown without the amount permission)
                ex.add(new CalcResult.Exception("deduction-carried-forward", "WARNING", d.orderType() + " " + d.ref()
                        + " is not fully recovered (" + reason + "); the rest is carried to the next run"));
            }
        }
        return new Outcome(lines, out, ex);
    }

    /** The amount due in the period: instalment (+ carried), whole balance on exit, never more than remaining. */
    private static BigDecimal due(Deduction d, BigDecimal base, boolean exit) {
        BigDecimal due;
        if (d.settleOnExit() && exit && d.remaining() != null) {
            due = d.remaining();
        } else if (d.pct() != null) {
            due = percent(base, d.pct()).add(d.carried());
        } else {
            due = d.amount() == null ? BigDecimal.ZERO : d.amount();
        }
        if (d.remaining() != null) {
            due = due.min(d.remaining());
        }
        return due.max(BigDecimal.ZERO).setScale(0, RoundingMode.HALF_UP);
    }

    /** {@code base x pct / 100}, rounded down to the VND (a cap is never exceeded by rounding). */
    private static BigDecimal percent(BigDecimal base, BigDecimal pct) {
        return base.multiply(pct).divide(HUNDRED, 0, RoundingMode.DOWN);
    }

    private static int rank(List<String> order, String type) {
        int i = order.indexOf(type);
        return i < 0 ? order.size() : i;
    }
}
