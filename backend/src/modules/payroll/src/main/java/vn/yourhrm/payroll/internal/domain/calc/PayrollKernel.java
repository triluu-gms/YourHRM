package vn.yourhrm.payroll.internal.domain.calc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.GrossUp;

/**
 * The payroll calculation kernel for one employment and one pay period (ADR-0009; US-PAY-043..051, US-PAY-054).
 * Deterministic: {@link BigDecimal} only, no clock, no I/O; the same input gives the same lines (NFR-PAY-002).
 *
 * <p>GROSS employees go through one {@link GrossToNet} pass. NET employees (BR-PAY-020, fixed net scope R2-19:
 * recurring components are net, OT and variable inputs are gross) are grossed up: the smallest monthly base whose
 * net-scope net reaches the agreed net (prorated over the paid days), found by integer bisection on the base in at
 * most {@value #MAX_ITERATIONS} steps (ADR-0009 §9); the full pass then runs on that base, so OT and bonuses are taxed
 * on top as gross. A period mixing GROSS and NET versions is calculated as GROSS on the contractual base salary, with
 * the exception {@code mixed-pay-basis}.
 */
public final class PayrollKernel {

    static final int MAX_ITERATIONS = 40;

    private PayrollKernel() {
    }

    public static CalcResult calculate(CalcInput in) {
        List<SalaryTerms> salaries = in.salaries();
        boolean anyNet = salaries.stream().anyMatch(SalaryTerms::net);
        boolean allNet = anyNet && salaries.stream().allMatch(SalaryTerms::net);
        if (!allNet) {
            GrossToNet.Pass pass = new GrossToNet(in, salaries, GrossToNet.Mode.FULL).run();
            List<CalcResult.Exception> ex = new ArrayList<>(pass.exceptions());
            if (anyNet) {
                ex.add(new CalcResult.Exception("mixed-pay-basis", "WARNING", "The period has GROSS and NET salary"
                        + " versions; it is calculated as GROSS on the contractual base salary"));
            }
            return pass.result(null, ex);
        }
        return grossUp(in, salaries);
    }

    private static CalcResult grossUp(CalcInput in, List<SalaryTerms> salaries) {
        SalaryTerms last = salaries.getLast();
        for (SalaryTerms s : salaries) {
            if (s.agreedNet() == null || s.agreedNet().signum() <= 0) {
                throw new CalcError("agreed-net-missing", "A NET salary version has no agreed net amount");
            }
        }
        BigDecimal anchor = last.agreedNet();
        // f(B) >= 0 <=> the net-scope package nets at least the agreed net; non-decreasing in B
        java.util.function.Function<BigDecimal, GrossToNet.Pass> netScope = b -> new GrossToNet(in,
                scaled(salaries, b, anchor), GrossToNet.Mode.NET_SCOPE).run();
        BigDecimal lo = BigDecimal.ZERO;
        BigDecimal hi = anchor;
        int iterations = 0;
        GrossToNet.Pass probe = netScope.apply(hi);
        while (probe.netScopeShortfall().signum() > 0) {
            lo = hi;
            hi = hi.multiply(BigDecimal.TWO);
            probe = netScope.apply(hi);
            if (++iterations > MAX_ITERATIONS) {
                throw new CalcError("gross-up-not-converged", "No gross base reaches the agreed net");
            }
        }
        BigDecimal target = probe.netScopeTarget();
        while (hi.subtract(lo).compareTo(BigDecimal.ONE) > 0) {
            if (++iterations > MAX_ITERATIONS) {
                throw new CalcError("gross-up-not-converged", "The gross-up did not converge in " + MAX_ITERATIONS
                        + " steps");
            }
            BigDecimal mid = lo.add(hi).divide(BigDecimal.TWO, 0, RoundingMode.DOWN);
            GrossToNet.Pass p = netScope.apply(mid);
            if (p.netScopeShortfall().signum() > 0) {
                lo = mid;
            } else {
                hi = mid;
                target = p.netScopeTarget();
            }
        }
        BigDecimal base = hi;
        GrossToNet.Pass scopeAtBase = netScope.apply(base);
        GrossToNet.Pass full = new GrossToNet(in, scaled(salaries, base, anchor), GrossToNet.Mode.FULL)
                .employerBornePit(scopeAtBase.totals().pit()).run();
        return full.result(new GrossUp(target, base, iterations, scopeAtBase.totals().pit()), full.exceptions());
    }

    /** The NET versions with their bases: {@code base} for the last one, proportional to the agreed net for others. */
    private static List<SalaryTerms> scaled(List<SalaryTerms> salaries, BigDecimal base, BigDecimal anchor) {
        return salaries.stream().map(s -> s.withBase(s.agreedNet().compareTo(anchor) == 0 ? base
                : base.multiply(s.agreedNet()).divide(anchor, 0, RoundingMode.HALF_UP))).toList();
    }
}
