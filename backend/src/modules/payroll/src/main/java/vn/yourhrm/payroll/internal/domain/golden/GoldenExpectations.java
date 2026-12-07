package vn.yourhrm.payroll.internal.domain.golden;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Line;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Diff;

/**
 * Compares the expected values of a scenario with a result (US-PAY-115): every listed value, to the dong; values not
 * listed are not checked. The keys are documented in the pack README.
 */
final class GoldenExpectations {

    private GoldenExpectations() {
    }

    static void kernel(Map<String, Object> expect, CalcResult r, String error, List<Diff> diffs) {
        String expectedError = GoldenData.str(expect.get("error"));
        if (expectedError != null || error != null) {
            if (!Objects.equals(expectedError, error)) {
                diffs.add(new Diff("error", String.valueOf(expectedError), String.valueOf(error), null));
            }
            return;
        }
        GoldenData.map(expect, "lines").forEach((k, v) -> amount("lines." + k, v, sum(r, k, Line::amount), diffs));
        GoldenData.map(expect, "taxable").forEach((k, v) -> amount("taxable." + k, v, sum(r, k, Line::taxable),
                diffs));
        GoldenData.map(expect, "exempt").forEach((k, v) -> amount("exempt." + k, v, sum(r, k, Line::exempt), diffs));
        GoldenData.map(expect, "quantity").forEach((k, v) -> amount("quantity." + k, v, sum(r, k, Line::quantity),
                diffs));
        for (Object o : GoldenData.list(expect, "absent")) {
            String k = GoldenData.str(o);
            if (r.lines().stream().anyMatch(l -> matches(l, k))) {
                diffs.add(new Diff("absent." + k, "no line", "line present", null));
            }
        }
        Map<String, Object> totals = new HashMap<>();
        CalcResult.Totals t = r.totals();
        totals.put("gross", t.gross());
        totals.put("employeeInsurance", t.employeeInsurance());
        totals.put("employerInsurance", t.employerInsurance());
        totals.put("taxableIncome", t.taxableIncome());
        totals.put("familyDeduction", t.familyDeduction());
        totals.put("assessable", t.assessable());
        totals.put("pit", t.pit());
        totals.put("deductions", t.deductions());
        totals.put("net", t.net());
        flat("totals.", GoldenData.map(expect, "totals"), totals, diffs);

        GoldenData.map(expect, "contributions").forEach((type, v) -> {
            CalcResult.Contribution c = r.contributions().stream().filter(x -> x.type().equals(type)).findFirst()
                    .orElse(null);
            if (c == null) {
                diffs.add(new Diff("contributions." + type, "a contribution", "none", null));
                return;
            }
            Map<String, Object> actual = new HashMap<>();
            actual.put("status", c.status());
            actual.put("reason", c.reason());
            actual.put("basis", c.basis());
            actual.put("cap", c.cap());
            actual.put("eeRatePct", c.eeRatePct());
            actual.put("erRatePct", c.erRatePct());
            actual.put("employee", c.employee());
            actual.put("employer", c.employer());
            flat("contributions." + type + ".", GoldenData.map(v), actual, diffs);
        });

        Map<String, Object> pitExpect = GoldenData.map(expect, "pit");
        if (!pitExpect.isEmpty()) {
            CalcResult.Pit p = r.pit();
            if (p == null) {
                diffs.add(new Diff("pit", "a PIT withholding", "none", null));
            } else {
                Map<String, Object> actual = new HashMap<>();
                actual.put("taxMonth", p.taxMonth() == null ? null : p.taxMonth().toString());
                actual.put("residency", p.residency());
                actual.put("method", p.method());
                actual.put("basis", p.basis());
                actual.put("familyApplied", p.familyApplied());
                actual.put("taxable", p.taxable());
                actual.put("exempt", p.exempt());
                actual.put("insurance", p.insurance());
                actual.put("selfDeduction", p.selfDeduction());
                actual.put("dependants", BigDecimal.valueOf(p.dependants()));
                actual.put("dependantDeduction", p.dependantDeduction());
                actual.put("otherDeductions", p.otherDeductions());
                actual.put("assessable", p.assessable());
                actual.put("monthTotal", p.monthTotal());
                actual.put("alreadyWithheld", p.alreadyWithheld());
                actual.put("amount", p.amount());
                actual.put("borneByEmployer", p.borneByEmployer());
                flat("pit.", pitExpect, actual, diffs);
            }
        }

        Map<String, Object> gu = GoldenData.map(expect, "grossUp");
        if (!gu.isEmpty()) {
            CalcResult.GrossUp g = r.grossedUp();
            if (g == null) {
                diffs.add(new Diff("grossUp", "a gross-up", "none", null));
            } else {
                Map<String, Object> actual = new HashMap<>();
                actual.put("target", g.target());
                actual.put("base", g.base());
                actual.put("employerPit", g.employerPit());
                flat("grossUp.", gu, actual, diffs);
            }
        }

        GoldenData.map(expect, "recoveries").forEach((ref, v) -> {
            CalcResult.Recovery c = r.recoveries().stream().filter(x -> x.ref().equals(ref)).findFirst()
                    .orElse(null);
            if (c == null) {
                diffs.add(new Diff("recoveries." + ref, "a recovery", "none", null));
                return;
            }
            Map<String, Object> actual = new HashMap<>();
            actual.put("due", c.due());
            actual.put("recovered", c.recovered());
            actual.put("carried", c.carried());
            actual.put("reason", c.reason());
            flat("recoveries." + ref + ".", GoldenData.map(v), actual, diffs);
        });

        List<String> codes = r.exceptions().stream().map(CalcResult.Exception::code).toList();
        for (Object o : GoldenData.list(expect, "exceptions")) {
            if (!codes.contains(GoldenData.str(o))) {
                diffs.add(new Diff("exceptions", GoldenData.str(o), String.valueOf(codes), null));
            }
        }
        for (Object o : GoldenData.list(expect, "noException")) {
            if (codes.contains(GoldenData.str(o))) {
                diffs.add(new Diff("noException", "no " + GoldenData.str(o), String.valueOf(codes), null));
            }
        }
        if (GoldenData.bool(expect, "noExceptions", false) && !codes.isEmpty()) {
            diffs.add(new Diff("exceptions", "[]", String.valueOf(codes), null));
        }
        if (expect.get("segments") != null) {
            amount("segments", expect.get("segments"), BigDecimal.valueOf(r.segments().size()), diffs);
        }
    }

    /** Compares {@code expected} key by key with {@code actual}: numbers by value, the rest as text. */
    static void flat(String prefix, Map<String, Object> expected, Map<String, Object> actual, List<Diff> diffs) {
        expected.forEach((k, v) -> {
            if (!actual.containsKey(k)) {
                throw new GoldenFormatException("unknown expected value " + prefix + k);
            }
            Object a = actual.get(k);
            if (GoldenData.numeric(v) && (a == null || a instanceof BigDecimal)) {
                amount(prefix + k, v, (BigDecimal) a, diffs);
            } else if (!Objects.equals(v == null ? null : GoldenData.str(v), a == null ? null : String.valueOf(a))) {
                diffs.add(new Diff(prefix + k, String.valueOf(v), String.valueOf(a), null));
            }
        });
    }

    private static void amount(String field, Object expected, BigDecimal actual, List<Diff> diffs) {
        BigDecimal e = GoldenData.dec(expected);
        BigDecimal a = actual == null ? BigDecimal.ZERO : actual;
        if (e.compareTo(a) != 0) {
            diffs.add(new Diff(field, e.toPlainString(), a.toPlainString(), a.subtract(e)));
        }
    }

    /** {@code CODE} or {@code CODE/DETAIL}. */
    private static boolean matches(Line l, String key) {
        int slash = key.indexOf('/');
        if (slash < 0) {
            return l.code().equals(key);
        }
        return l.code().equals(key.substring(0, slash)) && key.substring(slash + 1).equals(l.detail());
    }

    private static BigDecimal sum(CalcResult r, String key, Function<Line, BigDecimal> f) {
        return r.lines().stream().filter(l -> matches(l, key)).map(f).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
