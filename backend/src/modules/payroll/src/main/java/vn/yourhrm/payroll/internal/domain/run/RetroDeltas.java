package vn.yourhrm.payroll.internal.domain.run;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.AttendanceLine;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;

/**
 * The retro delta of one origin period (US-PAY-086, decision P14-03), pure: the origin attendance with T&amp;A's retro
 * delta lines applied, and the per-component difference between the recalculation "as known now" and what was paid
 * (the origin run plus earlier retro payments). Compared: earnings, allowances, employee and employer contributions
 * and the union dues; not PIT (settled in the payment month and at year end), not loans / advances / orders (recovered
 * by their own schedules), not variable-input deductions (the same inputs are replayed).
 */
public final class RetroDeltas {

    static final Set<String> KINDS = Set.of("EARNING", "ALLOWANCE", "EMPLOYEE_CONTRIBUTION", "EMPLOYER_CONTRIBUTION");

    private RetroDeltas() {
    }

    /** A T&amp;A retro delta line: signed {@code quantity} of {@code category} for the original segment {@code from}. */
    public record RetroLine(LocalDate from, String category, BigDecimal quantity, boolean precededByDayOt) {
    }

    /** What was paid of a component: amount and PIT-taxable part ({@code kind} null when unknown). */
    public record Amount(String code, String kind, BigDecimal amount, BigDecimal taxable) {
    }

    /** One component's delta. */
    public record Delta(String code, String kind, BigDecimal original, BigDecimal recalculated, BigDecimal delta,
            BigDecimal taxableDelta) {
    }

    /**
     * The origin attendance with the retro lines added to the line of the same original segment and category (a new
     * line from the segment start to {@code periodEnd} when there is none). {@code RETRO.} category prefixes are
     * removed.
     */
    public static List<AttendanceLine> withRetroLines(List<AttendanceLine> origin, List<RetroLine> retro,
            LocalDate periodEnd) {
        List<AttendanceLine> out = new ArrayList<>(origin);
        for (RetroLine r : retro) {
            String category = r.category().startsWith("RETRO.") ? r.category().substring(6) : r.category();
            boolean merged = false;
            for (int i = 0; i < out.size(); i++) {
                AttendanceLine l = out.get(i);
                if (l.from().equals(r.from()) && l.category().equals(category)
                        && l.precededByDayOt() == r.precededByDayOt()) {
                    out.set(i, new AttendanceLine(l.from(), l.to(), category, l.quantity().add(r.quantity()),
                            l.precededByDayOt()));
                    merged = true;
                    break;
                }
            }
            if (!merged) {
                out.add(new AttendanceLine(r.from(), periodEnd, category, r.quantity(), r.precededByDayOt()));
            }
        }
        return out;
    }

    static boolean compared(String code, String kind) {
        return kind != null && (KINDS.contains(kind) || "DEDUCTION".equals(kind) && KernelCodes.TU_EE.equals(code));
    }

    /**
     * The non-zero deltas, by component code.
     *
     * @param origin       what the origin run paid per code (its own lines, not the retro lines it paid)
     * @param paid         retro deltas of the same origin already paid, per code
     * @param recalculated the recalculation's lines
     */
    public static List<Delta> deltas(Map<String, Amount> origin, Map<String, Amount> paid,
            List<CalcResult.Line> recalculated) {
        Map<String, Amount> now = new TreeMap<>();
        for (CalcResult.Line l : recalculated) {
            if (!compared(l.code(), l.kind()) || l.detail() != null && l.detail().startsWith("RETRO:")) {
                continue;
            }
            Amount prev = now.get(l.code());
            BigDecimal taxable = l.taxable() == null ? BigDecimal.ZERO : l.taxable();
            now.put(l.code(), prev == null ? new Amount(l.code(), l.kind(), l.amount(), taxable)
                    : new Amount(l.code(), l.kind(), prev.amount().add(l.amount()), prev.taxable().add(taxable)));
        }
        Map<String, String> kinds = new TreeMap<>();
        now.forEach((c, a) -> kinds.put(c, a.kind()));
        origin.forEach((c, a) -> {
            if (compared(c, a.kind())) {
                kinds.putIfAbsent(c, a.kind());
            }
        });
        List<Delta> out = new ArrayList<>();
        for (Map.Entry<String, String> e : kinds.entrySet()) {
            String code = e.getKey();
            BigDecimal before = amount(origin.get(code)).add(amount(paid.get(code)));
            BigDecimal beforeTaxable = taxable(origin.get(code)).add(taxable(paid.get(code)));
            BigDecimal after = amount(now.get(code));
            BigDecimal delta = after.subtract(before);
            if (delta.signum() == 0) {
                continue;
            }
            BigDecimal taxableDelta = "EARNING".equals(e.getValue()) || "ALLOWANCE".equals(e.getValue())
                    ? taxable(now.get(code)).subtract(beforeTaxable) : null;
            out.add(new Delta(code, e.getValue(), before, after, delta, taxableDelta));
        }
        return out;
    }

    private static BigDecimal amount(Amount a) {
        return a == null || a.amount() == null ? BigDecimal.ZERO : a.amount();
    }

    private static BigDecimal taxable(Amount a) {
        return a == null || a.taxable() == null ? BigDecimal.ZERO : a.taxable();
    }
}
