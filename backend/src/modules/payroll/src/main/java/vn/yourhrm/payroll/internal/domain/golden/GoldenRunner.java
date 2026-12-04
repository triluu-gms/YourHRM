package vn.yourhrm.payroll.internal.domain.golden;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.PayrollKernel;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.payroll.internal.domain.pit.AnnualPit;
import vn.yourhrm.payroll.internal.domain.pit.CasualWithholding;
import vn.yourhrm.payroll.internal.domain.run.RunResults;
import vn.yourhrm.payroll.internal.domain.run.RunSnapshot;
import vn.yourhrm.shared.expression.CompiledFormula;

/**
 * Runs golden scenarios (US-PAY-115, NFR-PAY-008/002/003). For each scenario: the kernel version range, the inputs
 * built with the legal pack the expected values assume (or a draft pack, US-PAY-120), the calculation, the comparison
 * of every expected value to the dong, and the determinism check: the result hash of a plain run, of a run recording
 * its reads and of the replay from the sealed input snapshot (canonical JSON, as stored) must be identical.
 * Deterministic and pure: no clock, no I/O.
 */
public final class GoldenRunner {

    /** PASS / FAIL: an ACTIVE scenario ran; DISPUTED_RAN: a DISPUTED one ran (never fails); the others did not run. */
    public enum Verdict {
        PASS, FAIL, DISPUTED_RAN, PENDING, SKIPPED_KERNEL, AFFECTED
    }

    /**
     * One expected value against the calculated one; {@code delta} = actual - expected for amounts.
     */
    public record Diff(String field, String expected, String actual, BigDecimal delta) {
    }

    /**
     * @param legalChanged keys (with the date read) whose draft value differs from the value the expected amounts
     *                     assume: the scenario is AFFECTED by the draft, its diffs are information for the reviewer
     * @param resultSha256 the hash of the canonical result (KERNEL target), null otherwise
     * @param deterministic plain run, recording run and snapshot replay gave the same hash
     */
    public record Outcome(GoldenScenario scenario, Verdict verdict, List<Diff> diffs, String error,
            String resultSha256, boolean deterministic, List<String> legalChanged) {

        public Outcome {
            diffs = List.copyOf(diffs);
            legalChanged = List.copyOf(legalChanged);
        }
    }

    private GoldenRunner() {
    }

    /** Whether {@code kernelVersion} (e.g. {@code 1.0}) is in the scenario's {@code [since, until)} range. */
    public static boolean applies(GoldenScenario s, String kernelVersion) {
        return compare(kernelVersion, s.since()) >= 0 && (s.until() == null || compare(kernelVersion, s.until()) < 0);
    }

    /** Runs a scenario with the legal pack its expected values assume. */
    public static Outcome run(GoldenScenario s, GoldenLegalPack pack, String kernelVersion) {
        return run(s, pack, null, kernelVersion);
    }

    /**
     * Runs a scenario. With a {@code draft} source the calculation reads the draft values (the scenario's own
     * overrides stay on top); a scenario whose reads differ from the assumed pack is {@link Verdict#AFFECTED}.
     */
    public static Outcome run(GoldenScenario s, GoldenLegalPack pack, LegalSource draft, String kernelVersion) {
        if (!applies(s, kernelVersion)) {
            return new Outcome(s, Verdict.SKIPPED_KERNEL, List.of(), null, null, true, List.of());
        }
        if (GoldenScenario.PENDING.equals(s.status())) {
            return new Outcome(s, Verdict.PENDING, List.of(), null, null, true, List.of());
        }
        GoldenLegalPack assumed = pack.with(s.legalOverrides());
        LegalSource base = draft == null ? assumed.source() : overlay(draft, s.legalOverrides());
        Map<String, Object> reads = new TreeMap<>();
        LegalSource recording = (key, asOf) -> {
            Optional<Object> v = base.value(key, asOf);
            reads.put(key + "@" + asOf, v.map(GoldenRunner::canon).orElse(null));
            return v;
        };
        List<Diff> diffs = new ArrayList<>();
        String error = null;
        String sha = null;
        boolean deterministic = true;
        try {
            switch (s.target()) {
                case "KERNEL" -> {
                    KernelRun k = kernel(s, recording);
                    sha = k.sha;
                    deterministic = k.deterministic;
                    error = k.error;
                    GoldenExpectations.kernel(s.expect(), k.result, k.error, diffs);
                }
                case "CASUAL" -> casual(s, recording, diffs);
                case "ANNUAL_PIT" -> annual(s, recording, diffs);
                case "RETRO" -> GoldenSpecialTargets.retro(s, recording, diffs);
                case "SEVERANCE" -> GoldenSpecialTargets.severance(s, recording, diffs);
                default -> throw new GoldenFormatException(s.id() + ": target " + s.target() + " cannot run");
            }
        } catch (GoldenFormatException e) {
            throw e;
        } catch (RuntimeException e) {
            error = e.getClass().getSimpleName() + ": " + e.getMessage();
            diffs.add(new Diff("run", "a result", error, null));
        }
        List<String> changed = new ArrayList<>();
        if (draft != null) {
            for (Map.Entry<String, Object> e : reads.entrySet()) {
                String key = e.getKey().substring(0, e.getKey().indexOf('@'));
                LocalDate asOf = LocalDate.parse(e.getKey().substring(e.getKey().indexOf('@') + 1));
                Object expected = assumed.value(key, asOf).map(GoldenRunner::canon).orElse(null);
                if (!Objects.equals(expected, e.getValue())) {
                    changed.add(e.getKey());
                }
            }
        }
        Verdict v;
        if (!changed.isEmpty()) {
            v = Verdict.AFFECTED;
        } else if (GoldenScenario.DISPUTED.equals(s.status())) {
            v = Verdict.DISPUTED_RAN;
        } else {
            v = diffs.isEmpty() && deterministic ? Verdict.PASS : Verdict.FAIL;
        }
        if (!deterministic) {
            diffs.add(new Diff("determinism", "identical hash on run, recording run and snapshot replay",
                    "different", null));
        }
        return new Outcome(s, v, diffs, error, sha, deterministic, changed);
    }

    private record KernelRun(CalcResult result, String error, String sha, boolean deterministic) {
    }

    private static KernelRun kernel(GoldenScenario s, LegalSource legal) {
        GoldenInputs.Built built = GoldenInputs.build(s.id(), s.input(), legal);
        CalcResult first;
        try {
            first = PayrollKernel.calculate(built.input());
        } catch (CalcError e) {
            return new KernelRun(null, e.code(), null, true);
        }
        String h1 = RunResults.sha256(first);
        // replay 1: the recording pass of a run
        RunSnapshot.Recorder rec = new RunSnapshot.Recorder(built.input());
        String h2 = RunResults.sha256(PayrollKernel.calculate(rec.input()));
        // replay 2: from the sealed snapshot in its stored (canonical) form, formulas recompiled from their text
        Map<UUID, CompiledFormula> compiled = new HashMap<>();
        built.formulas().forEach((code, ref) -> compiled.put(ref.versionId(),
                built.input().components().get(code).formula()));
        @SuppressWarnings("unchecked")
        Map<String, Object> stored = (Map<String, Object>) CanonicalJson.normalise(
                RunSnapshot.encode(rec, built.formulas(), Map.of("goldenScenario", s.id())));
        CalcInput replay = RunSnapshot.decode(stored, ref -> compiled.get(ref.versionId()));
        String h3 = RunResults.sha256(PayrollKernel.calculate(replay));
        return new KernelRun(first, null, h1, h1.equals(h2) && h1.equals(h3));
    }

    private static void casual(GoldenScenario s, LegalSource legal, List<Diff> diffs) {
        Map<String, Object> in = s.input();
        LocalDate asOf = GoldenData.date(in, "paymentDate");
        if (asOf == null) {
            throw new GoldenFormatException(s.id() + ": a CASUAL scenario needs input.paymentDate");
        }
        BigDecimal gross = GoldenData.dec(in, "gross");
        CasualWithholding.Decision d = CasualWithholding.decide(gross, GoldenData.bool(in, "nonResident", false),
                GoldenData.bool(in, "commitment", false),
                required(legal, PayrollLegalKeys.PIT_CASUAL_RATE, asOf),
                required(legal, PayrollLegalKeys.PIT_NON_RESIDENT_RATE, asOf),
                required(legal, PayrollLegalKeys.PIT_CASUAL_THRESHOLD, asOf));
        Map<String, Object> actual = new HashMap<>();
        actual.put("method", d.method());
        actual.put("pit", d.pit());
        actual.put("net", d.net(gross));
        GoldenExpectations.flat("", s.expect(), actual, diffs);
    }

    private static void annual(GoldenScenario s, LegalSource legal, List<Diff> diffs) {
        Map<String, Object> in = s.input();
        List<AnnualPit.Month> months = new ArrayList<>();
        for (Object o : GoldenData.list(in, "months")) {
            Map<String, Object> m = GoldenData.map(o);
            months.add(new AnnualPit.Month(GoldenData.date(m, "month"), GoldenData.str(m, "source", "RUN"),
                    nz(GoldenData.dec(m, "taxable")), nz(GoldenData.dec(m, "insurance")),
                    nz(GoldenData.dec(m, "otherDeductions")), nz(GoldenData.dec(m, "withheld"))));
        }
        AnnualPit.Result r = AnnualPit.compute(months, GoldenData.integer(in, "selfMonths", 12),
                GoldenData.integer(in, "dependantMonths", 0), legal, GoldenData.integer(in, "taxYear", 0),
                GoldenData.date(in, "employedFrom"), GoldenData.date(in, "employedTo"));
        Map<String, Object> actual = new HashMap<>();
        actual.put("taxable", r.taxable());
        actual.put("insurance", r.insurance());
        actual.put("otherDeductions", r.otherDeductions());
        actual.put("selfDeduction", r.selfDeduction());
        actual.put("dependantDeduction", r.dependantDeduction());
        actual.put("assessable", r.assessable());
        actual.put("due", r.due());
        actual.put("withheld", r.withheld());
        actual.put("refund", r.refund());
        actual.put("payable", r.payable());
        actual.put("missingMonths", BigDecimal.valueOf(r.missingMonths().size()));
        GoldenExpectations.flat("", s.expect(), actual, diffs);
    }

    /**
     * The value of a legal parameter for comparing the draft with the assumed pack: canonical JSON, every number
     * (Integer, Long, Double from JSON, BigDecimal, numeric text) as the same plain decimal text, so a draft value
     * equal to the pack's in another representation does not mark the scenario affected.
     */
    static Object canon(Object value) {
        Object v = CanonicalJson.normalise(value);
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new TreeMap<>();
            m.forEach((k, x) -> out.put(String.valueOf(k), canon(x)));
            return out;
        }
        if (v instanceof List<?> l) {
            return l.stream().map(GoldenRunner::canon).toList();
        }
        if (v instanceof Number n) {
            BigDecimal d = n instanceof BigDecimal b ? b : new BigDecimal(n.toString());
            return d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString();
        }
        if (v instanceof String str) {
            try {
                BigDecimal d = new BigDecimal(str.strip());
                return d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString();
            } catch (NumberFormatException e) {
                return str;
            }
        }
        return v;
    }

    private static BigDecimal required(LegalSource legal, String key, LocalDate asOf) {
        Object v = legal.value(key, asOf).orElseThrow(() -> new CalcError("legal-parameter-missing",
                "Legal parameter " + key + " is not defined on " + asOf));
        return GoldenData.dec(v);
    }

    private static LegalSource overlay(LegalSource draft, Map<String, Object> overrides) {
        if (overrides.isEmpty()) {
            return draft;
        }
        return (key, asOf) -> overrides.containsKey(key) ? Optional.of(overrides.get(key)) : draft.value(key, asOf);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /** Compares dotted numeric versions ({@code 1.0} &lt; {@code 1.10}). */
    static int compare(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? Integer.parseInt(x[i]) : 0;
            int q = i < y.length ? Integer.parseInt(y[i]) : 0;
            if (p != q) {
                return Integer.compare(p, q);
            }
        }
        return 0;
    }
}
