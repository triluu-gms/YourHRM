package vn.yourhrm.payroll.internal.domain.run;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Line;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Totals;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;

/**
 * Result helpers of a run (NFR-PAY-002/003, US-PAY-032/041): the canonical form and hash of an employee's result,
 * the PIT finalisation adjustment line (US-PAY-080), and the change between two calculations.
 */
public final class RunResults {

    /** Line of the year-end PIT finalisation: positive = extra PIT withheld, negative = PIT refunded. */
    public static final String PIT_FINALISATION = "PIT_FINALISATION";

    private RunResults() {
    }

    /** The canonical result: the lines in kernel order and the totals (no ids, no timestamps). */
    public static Map<String, Object> canonical(CalcResult r) {
        List<Object> lines = new ArrayList<>();
        for (Line l : r.lines()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("code", l.code());
            x.put("kind", l.kind());
            x.put("detail", l.detail());
            x.put("from", l.segmentFrom());
            x.put("to", l.segmentTo());
            x.put("qty", l.quantity());
            x.put("rate", l.rate());
            x.put("unrounded", l.amountUnrounded());
            x.put("amount", l.amount());
            x.put("taxable", l.taxable());
            x.put("exempt", l.exempt());
            lines.add(x);
        }
        Totals t = r.totals();
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("gross", t.gross());
        totals.put("employeeInsurance", t.employeeInsurance());
        totals.put("employerInsurance", t.employerInsurance());
        totals.put("taxableIncome", t.taxableIncome());
        totals.put("familyDeduction", t.familyDeduction());
        totals.put("assessable", t.assessable());
        totals.put("pit", t.pit());
        totals.put("deductions", t.deductions());
        totals.put("net", t.net());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lines", lines);
        m.put("totals", totals);
        return m;
    }

    public static String sha256(CalcResult r) {
        return CanonicalJson.sha256Hex(CanonicalJson.write(canonical(r)));
    }

    /**
     * The result with the PENDING PIT finalisation adjustments of the employee (US-PAY-080, BR-PAY-057): one
     * {@value #PIT_FINALISATION} deduction line of {@code payable - refund} (a refund is a negative deduction), the
     * deductions and the net corrected. Unchanged when both are zero. {@code [verify-legal]} whether the extra tax of
     * a finalisation is reported in the 05/KK of the payment month: it is not put into the month's PIT withholding.
     */
    public static CalcResult withPitFinalisation(CalcResult r, BigDecimal payable, BigDecimal refund) {
        BigDecimal amount = nz(payable).subtract(nz(refund));
        if (amount.signum() == 0) {
            return r;
        }
        Totals t = r.totals();
        BigDecimal net = t.net().subtract(amount);
        List<Line> lines = new ArrayList<>();
        java.time.LocalDate from = null;
        java.time.LocalDate to = null;
        for (Line l : r.lines()) {
            if (KernelCodes.NET_PAY.equals(l.code())) {
                from = l.segmentFrom();
                to = l.segmentTo();
                lines.add(new Line(PIT_FINALISATION, "Điều chỉnh quyết toán thuế TNCN", "DEDUCTION",
                        amount.signum() > 0 ? "PAYABLE" : "REFUND", from, to, null, null, amount, amount, null,
                        null));
                lines.add(new Line(l.code(), l.name(), l.kind(), l.detail(), l.segmentFrom(), l.segmentTo(),
                        l.quantity(), l.rate(), net, net, l.taxable(), l.exempt()));
            } else {
                lines.add(l);
            }
        }
        if (from == null) {
            lines.add(new Line(PIT_FINALISATION, "Điều chỉnh quyết toán thuế TNCN", "DEDUCTION",
                    amount.signum() > 0 ? "PAYABLE" : "REFUND", null, null, null, null, amount, amount, null, null));
        }
        Totals adjusted = new Totals(t.gross(), t.employeeInsurance(), t.employerInsurance(), t.taxableIncome(),
                t.familyDeduction(), t.assessable(), t.pit(), t.deductions().add(amount), net);
        return new CalcResult(r.segments(), lines, adjusted, r.grossedUp(), r.contributions(), r.exceptions(),
                r.pit());
    }

    /** Amount per component code (summed over segments and details). */
    public static Map<String, BigDecimal> byComponent(List<Line> lines) {
        Map<String, BigDecimal> out = new TreeMap<>();
        for (Line l : lines) {
            out.merge(l.code(), l.amount(), BigDecimal::add);
        }
        return out;
    }

    /** One changed component of an employment between two calculations. */
    public record Change(String kind, String componentCode, BigDecimal previous, BigDecimal current,
            BigDecimal delta) {
    }

    /**
     * The changes from {@code previous} to {@code current} (amounts per component code). {@code previous} null = the
     * employment is new (every component ADDED); {@code current} null = it left the run (every component REMOVED).
     */
    public static List<Change> changes(Map<String, BigDecimal> previous, Map<String, BigDecimal> current) {
        List<Change> out = new ArrayList<>();
        TreeSet<String> codes = new TreeSet<>();
        if (previous != null) {
            codes.addAll(previous.keySet());
        }
        if (current != null) {
            codes.addAll(current.keySet());
        }
        for (String code : codes) {
            BigDecimal p = previous == null ? null : previous.get(code);
            BigDecimal c = current == null ? null : current.get(code);
            if (p != null && c != null) {
                if (p.compareTo(c) != 0) {
                    out.add(new Change("CHANGED", code, p, c, c.subtract(p)));
                }
            } else if (c != null) {
                if (previous == null || c.signum() != 0) {
                    out.add(new Change("ADDED", code, null, c, c));
                }
            } else if (p != null && (current == null || p.signum() != 0)) {
                out.add(new Change("REMOVED", code, p, null, p.negate()));
            }
        }
        return out;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
