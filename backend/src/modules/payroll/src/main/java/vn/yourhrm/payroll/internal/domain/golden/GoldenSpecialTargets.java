package vn.yourhrm.payroll.internal.domain.golden;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Adjustment;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.PayrollKernel;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Diff;
import vn.yourhrm.payroll.internal.domain.run.RetroDeltas;
import vn.yourhrm.payroll.internal.domain.settlement.Severance;
import vn.yourhrm.payroll.internal.domain.settlement.SettlementItems;

/**
 * The RETRO and SEVERANCE golden targets (US-PAY-119). They drive the same pure domain functions the application
 * services call, never a database:
 * <ul>
 *   <li>RETRO: the origin period is calculated as it was paid, then recalculated "as known now" with the origin
 *       period's legal values and compared per component ({@link RetroDeltas#recalculate}, as {@code RetroPay}); the
 *       deltas become the paying run's {@code RETRO:yyyy-MM} adjustments ({@link RetroDeltas#adjustments}) and, with a
 *       {@code paymentPeriod}, the paying period is calculated with them.</li>
 *   <li>SEVERANCE: {@link Severance#compute} (service months less UI months, half-year rounding, 6-month average
 *       basis, amount, as {@code SeveranceService}) and the PIT split of the item ({@link SettlementItems#severance}).
 *       </li>
 * </ul>
 */
final class GoldenSpecialTargets {

    /** Keys of a RETRO input that are not kernel input. */
    private static final Set<String> RETRO_KEYS = Set.of("originPeriod", "paymentPeriod", "paidWith", "knownNow",
            "salary", "attendanceDelta", "dependantsBefore", "dependantsNow");

    private GoldenSpecialTargets() {
    }

    // ---------------------------------------------------------------- RETRO

    static void retro(GoldenScenario s, LegalSource legal, List<Diff> diffs) {
        Map<String, Object> in = s.input();
        Map<String, Object> base = new LinkedHashMap<>(in);
        RETRO_KEYS.forEach(base::remove);
        Map<String, Object> originPeriod = GoldenData.map(in, "originPeriod");
        if (originPeriod.isEmpty()) {
            throw new GoldenFormatException(s.id() + ": a RETRO scenario needs input.originPeriod");
        }
        Object single = in.get("salary");
        Map<String, Object> origin = kernelInput(base, originPeriod, salaries(s.id(), in.get("paidWith"), single,
                base), in.get("dependantsBefore"));
        Map<String, Object> now = kernelInput(base, originPeriod, salaries(s.id(), in.get("knownNow"), single, base),
                in.get("dependantsNow"));

        CalcInput originInput = GoldenInputs.build(s.id(), origin, legal).input();
        CalcResult paid = PayrollKernel.calculate(originInput);
        CalcInput nowInput = GoldenInputs.build(s.id(), now, legal).input();
        LocalDate start = originInput.period().start();
        LocalDate end = originInput.period().end();
        List<RetroDeltas.RetroLine> retroLines = new ArrayList<>();
        GoldenData.map(in, "attendanceDelta").forEach((category, qty) -> retroLines.add(new RetroDeltas.RetroLine(
                start, category, GoldenData.dec(qty), false)));
        nowInput = nowInput.withAttendanceAndInputs(RetroDeltas.withRetroLines(nowInput.attendance(), retroLines,
                end), nowInput.inputs());

        RetroDeltas.Recalculation rc = RetroDeltas.recalculate(nowInput, RetroDeltas.amounts(paid.lines()),
                Map.of());
        LocalDate originMonth = start.withDayOfMonth(1);
        List<Adjustment> adjustments = RetroDeltas.adjustments(rc.deltas(), originMonth, start, end);
        String detail = RetroDeltas.detail(originMonth);

        Map<String, BigDecimal> lines = new TreeMap<>();
        String pitMonth = null;
        Map<String, Object> paymentPeriod = GoldenData.map(in, "paymentPeriod");
        if (paymentPeriod.isEmpty()) {
            adjustments.forEach(a -> lines.merge(a.code(), a.amount(), BigDecimal::add));
        } else {
            // the paying period, with the retro adjustments: PIT is taxed in the payment month (P14-03)
            CalcInput pay = GoldenInputs.build(s.id(), kernelInput(base, paymentPeriod, salaries(s.id(),
                    in.get("knownNow"), single, base), in.get("dependantsNow")), legal).input()
                    .withAdjustments(adjustments);
            CalcResult r = PayrollKernel.calculate(pay);
            r.lines().stream().filter(l -> detail.equals(l.detail()))
                    .forEach(l -> lines.merge(l.code(), l.amount(), BigDecimal::add));
            pitMonth = r.pit() == null || r.pit().taxMonth() == null ? null
                    : YearMonth.from(r.pit().taxMonth()).toString();
        }

        BigDecimal contributions = BigDecimal.ZERO;
        BigDecimal pit = BigDecimal.ZERO;
        String siMonth = null;
        for (Adjustment a : adjustments) {
            if (a.kind().endsWith("_CONTRIBUTION")) {
                contributions = contributions.add(a.amount());
                siMonth = a.detail().substring("RETRO:".length());
            } else if ("PIT".equals(a.kind())) {
                pit = pit.add(a.amount());
            }
        }

        Map<String, Object> expect = s.expect();
        Map<String, Object> exp = GoldenData.map(expect, "retroLines");
        exp.forEach((code, v) -> {
            BigDecimal e = GoldenData.dec(v);
            BigDecimal a = lines.getOrDefault(code, BigDecimal.ZERO);
            if (e.compareTo(a) != 0) {
                diffs.add(new Diff("retroLines." + code, e.toPlainString(), a.toPlainString(), a.subtract(e)));
            }
        });
        if (expect.containsKey("exceptions")) {
            Set<String> want = new TreeSet<>();
            GoldenData.list(expect, "exceptions").forEach(o -> want.add(GoldenData.str(o)));
            Set<String> got = new TreeSet<>();
            rc.result().exceptions().forEach(x -> got.add(x.code()));
            if (!want.equals(got)) {
                diffs.add(new Diff("exceptions", want.toString(), got.toString(), null));
            }
        }
        Map<String, Object> actual = new HashMap<>();
        actual.put("siDelta", contributions);
        actual.put("pitDelta", pit);
        actual.put("siAdjustmentMonth", siMonth);
        actual.put("pitMonth", pitMonth);
        Map<String, Object> rest = new LinkedHashMap<>(expect);
        rest.remove("retroLines");
        rest.remove("exceptions");
        GoldenExpectations.flat("", rest, actual, diffs);
    }

    /** The kernel input of one period: the scenario input, its period replaced, the salaries and dependants given. */
    private static Map<String, Object> kernelInput(Map<String, Object> base, Map<String, Object> period,
            List<Object> salaries, Object dependants) {
        Map<String, Object> out = new LinkedHashMap<>(base);
        out.put("period", GoldenData.merge(GoldenData.map(base, "period"), period));
        out.put("salaries", salaries);
        if (dependants != null) {
            Map<String, Object> employee = new LinkedHashMap<>(GoldenData.map(base, "employee"));
            employee.put("dependants", dependants);
            out.put("employee", employee);
        }
        return out;
    }

    /** {@code paidWith} / {@code knownNow}: a monthly GROSS base, or {@code {salaries: [...]}}; else {@code salary}. */
    private static List<Object> salaries(String id, Object version, Object single, Map<String, Object> base) {
        Object v = version != null ? version : single;
        if (v == null) {
            List<Object> l = GoldenData.list(base, "salaries");
            if (l.isEmpty()) {
                throw new GoldenFormatException(id + ": a RETRO scenario needs paidWith / knownNow, salary or"
                        + " salaries");
            }
            return l;
        }
        if (v instanceof Map<?, ?>) {
            return GoldenData.list(GoldenData.map(v), "salaries");
        }
        return List.of(Map.of("basis", "GROSS", "base", GoldenData.str(v)));
    }

    // ---------------------------------------------------------------- SEVERANCE

    static void severance(GoldenScenario s, LegalSource legal, List<Diff> diffs) {
        Map<String, Object> in = s.input();
        String kind = GoldenData.str(in, "kind", "SEVERANCE").toUpperCase();
        if (!"SEVERANCE".equals(kind) && !"JOB_LOSS".equals(kind)) {
            throw new GoldenFormatException(s.id() + ": kind is SEVERANCE or JOB_LOSS");
        }
        LocalDate end = GoldenData.date(in, "endDate");
        if (end == null) {
            end = GoldenData.date(GoldenData.map(in, "period"), "end");
        }
        Map<String, Object> actual = new HashMap<>();
        BigDecimal statutory = GoldenData.dec(in, "statutory");
        if (statutory == null) {
            boolean jobLoss = "JOB_LOSS".equals(kind);
            Severance.Rules rules = new Severance.Rules(
                    required(legal, jobLoss ? PayrollLegalKeys.JOB_LOSS_MONTHS_PER_YEAR
                            : PayrollLegalKeys.SEVERANCE_MONTHS_PER_YEAR, end),
                    required(legal, PayrollLegalKeys.SEVERANCE_HALF_YEAR_MONTHS, end),
                    jobLoss ? required(legal, PayrollLegalKeys.JOB_LOSS_MIN_MONTHS, end) : null,
                    required(legal, PayrollLegalKeys.SEVERANCE_BASIS_MONTHS, end).intValue());
            List<Severance.ServicePeriod> periods = new ArrayList<>();
            BigDecimal ui = BigDecimal.ZERO;
            LocalDate serviceFrom = GoldenData.date(in, "serviceFrom");
            BigDecimal notCovered = GoldenData.dec(in, "serviceMonthsNotCovered");
            if (serviceFrom != null) {
                periods.add(new Severance.ServicePeriod("WORKED", serviceFrom, end));
                LocalDate uiFrom = GoldenData.date(in, "bhtnFrom");
                if (uiFrom != null) {
                    ui = Severance.months(uiFrom, end);
                }
            } else if (notCovered != null) {
                // a WORKED period of exactly that many months ending on the termination date, no UI months
                periods.add(new Severance.ServicePeriod("WORKED", end.plusDays(1).minusMonths(notCovered.intValue()),
                        end));
            } else {
                throw new GoldenFormatException(s.id() + ": a SEVERANCE scenario needs serviceFrom,"
                        + " serviceMonthsNotCovered or statutory");
            }
            BigDecimal average = GoldenData.dec(in, "average6m");
            if (average == null) {
                throw new GoldenFormatException(s.id() + ": a SEVERANCE scenario needs average6m");
            }
            List<Severance.Salary> salaries = List.of(new Severance.Salary(LocalDate.of(1900, 1, 1), null, average));
            Severance.Result r = Severance.compute(kind, periods, ui, salaries, end, rules);
            statutory = r.amount();
            actual.put("serviceYears", r.countedYears());
            actual.put("months", Severance.allowanceMonths(kind, r.countedYears(), rules));
            actual.put("basis", r.basis());
        }
        BigDecimal paid = GoldenData.dec(in, "paid");
        SettlementItems.Item item = SettlementItems.severance(kind, statutory, paid == null ? statutory : paid);
        actual.put("amount", statutory);
        actual.put("taxable", item.taxable());
        actual.put("pitExempt", item.amount().subtract(item.taxable()));
        GoldenExpectations.flat("", s.expect(), actual, diffs);
    }

    private static BigDecimal required(LegalSource legal, String key, LocalDate asOf) {
        Object v = legal.value(key, asOf).orElseThrow(() -> new CalcError("legal-parameter-missing",
                "Legal parameter " + key + " is not defined on " + asOf));
        return GoldenData.dec(v);
    }
}
