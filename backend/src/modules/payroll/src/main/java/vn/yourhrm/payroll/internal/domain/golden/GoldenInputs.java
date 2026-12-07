package vn.yourhrm.payroll.internal.domain.golden;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.AttendanceLine;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ComponentDef;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ContractAllowance;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.VariableInput;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.GrossNetScope;
import vn.yourhrm.payroll.internal.domain.component.NonProratedRule;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.component.ProrationBasis;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;
import vn.yourhrm.payroll.internal.domain.formula.PayrollCatalog;
import vn.yourhrm.payroll.internal.domain.formula.PayrollFunctions;
import vn.yourhrm.payroll.internal.domain.run.RunSnapshot.FormulaRef;
import vn.yourhrm.shared.expression.CompileResult;
import vn.yourhrm.shared.expression.Limits;
import vn.yourhrm.shared.expression.Yfl;
import vn.yourhrm.shared.expression.YflType;

/**
 * Builds the kernel input of a KERNEL scenario (US-PAY-115) from its {@code input} section. Every field has the
 * default written in the pack README; the scenario states only what matters to it.
 */
final class GoldenInputs {

    /** The kernel input and the sealed text of its formula components (for the snapshot replay). */
    record Built(CalcInput input, Map<String, FormulaRef> formulas) {
    }

    /** Attendance categories a scenario formula may read besides those of its own timesheet. */
    private static final Set<String> CATEGORIES = Set.of("WORKED_DAYS", "WORKED_HOURS", "HOLIDAY_DAYS",
            "PAID_LEAVE_DAYS.ANNUAL", "UNPAID_DAYS.PERSONAL", "SI_LEAVE_DAYS.SICK", "NIGHT_HOURS");

    private GoldenInputs() {
    }

    static Built build(String id, Map<String, Object> in, LegalSource legal) {
        Map<String, Object> pm = GoldenData.map(in, "period");
        LocalDate start = GoldenData.date(pm, "start");
        LocalDate end = GoldenData.date(pm, "end");
        if (start == null || end == null) {
            throw new GoldenFormatException(id + ": input.period needs start and end");
        }
        Set<LocalDate> holidays = new LinkedHashSet<>();
        GoldenData.list(pm, "holidays").forEach(h -> holidays.add(GoldenData.date(h)));
        String week = GoldenData.str(pm, "workingDays", "MON_FRI");
        Predicate<LocalDate> working = d -> !holidays.contains(d) && switch (week) {
            case "MON_FRI" -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY;
            case "MON_SAT" -> d.getDayOfWeek() != DayOfWeek.SUNDAY;
            case "ALL" -> true;
            default -> throw new GoldenFormatException(id + ": workingDays is MON_FRI, MON_SAT or ALL");
        };
        CalcInput.Period period = new CalcInput.Period(start, end, GoldenData.dec(pm, "stdDays"),
                GoldenData.dec(pm, "stdHours"), working,
                GoldenData.list(pm, "legalChanges").stream().map(GoldenData::date).toList());

        Map<String, Object> em = GoldenData.map(in, "employee");
        Set<String> insured = new LinkedHashSet<>();
        Object ins = em.get("insured");
        if (ins == null) {
            insured.addAll(List.of("SI", "HI", "UI", "OA_OD"));
        } else {
            GoldenData.list(ins).forEach(x -> insured.add(GoldenData.str(x)));
        }
        CalcInput.Employee employee = new CalcInput.Employee(
                Optional.ofNullable(GoldenData.date(em, "hireDate")).orElse(LocalDate.of(2020, 1, 1)),
                GoldenData.date(em, "endDate"), GoldenData.str(em, "residency", "RESIDENT"),
                GoldenData.str(em.get("pitMethod")), GoldenData.integer(em, "dependants", 0),
                GoldenData.bool(em, "family", true), insured, GoldenData.str(em, "region", "I"), Map.of(),
                GoldenData.bool(em, "unionMember", false), GoldenData.bool(em, "kpcd", false),
                GoldenData.dec(em, "oaOdRatePct"));

        List<SalaryTerms> salaries = new ArrayList<>();
        for (Object o : GoldenData.list(in, "salaries")) {
            Map<String, Object> s = GoldenData.map(o);
            List<ContractAllowance> allowances = new ArrayList<>();
            for (Object a : GoldenData.list(s, "allowances")) {
                Map<String, Object> am = GoldenData.map(a);
                allowances.add(new ContractAllowance(GoldenData.str(am.get("code")), GoldenData.dec(am, "amount"),
                        GoldenData.bool(am, "inSi", false)));
            }
            String basis = GoldenData.str(s, "basis", "GROSS");
            BigDecimal base = GoldenData.dec(s, "base");
            BigDecimal agreedNet = GoldenData.dec(s, "agreedNet");
            salaries.add(new SalaryTerms(Optional.ofNullable(GoldenData.date(s, "from")).orElse(LocalDate.of(2020,
                    1, 1)), GoldenData.date(s, "to"), basis, GoldenData.str(s, "kind", "MONTHLY"),
                    base == null ? agreedNet : base, agreedNet, GoldenData.dec(s, "siSalary"),
                    GoldenData.dec(s, "probationPct"), allowances));
        }

        List<AttendanceLine> attendance = new ArrayList<>();
        for (Object o : GoldenData.list(in, "attendance")) {
            Map<String, Object> a = GoldenData.map(o);
            attendance.add(new AttendanceLine(Optional.ofNullable(GoldenData.date(a, "from")).orElse(start),
                    Optional.ofNullable(GoldenData.date(a, "to")).orElse(end), GoldenData.str(a.get("category")),
                    GoldenData.dec(a, "qty"), GoldenData.bool(a, "afterDayOt", false)));
        }

        List<VariableInput> inputs = new ArrayList<>();
        for (Object o : GoldenData.list(in, "inputs")) {
            Map<String, Object> v = GoldenData.map(o);
            inputs.add(new VariableInput(GoldenData.str(v.get("code")), GoldenData.dec(v, "amount"),
                    GoldenData.date(v, "date")));
        }

        // components: codes first (formulas may reference each other), then definitions
        List<Map<String, Object>> raw = GoldenData.list(in, "components").stream().map(GoldenData::map).toList();
        Set<String> codes = new LinkedHashSet<>(List.of(KernelCodes.BASE_SALARY, KernelCodes.LEAVE_PAY,
                KernelCodes.OT_PAY, KernelCodes.NIGHT_PAY));
        raw.forEach(c -> codes.add(GoldenData.str(c.get("code"))));
        Set<String> categories = new LinkedHashSet<>(CATEGORIES);
        attendance.forEach(a -> categories.add(a.category()));
        PayrollCatalog catalog = new PayrollCatalog(codes, Map.of(), Set.of(), categories,
                k -> legal.value(k, start));
        Map<String, ComponentDef> components = new LinkedHashMap<>();
        Map<String, FormulaRef> formulas = new LinkedHashMap<>();
        for (Map<String, Object> c : raw) {
            ComponentDef d = component(id, c, catalog, formulas);
            components.put(d.code(), d);
        }

        Map<String, Object> pt = GoldenData.map(in, "pit");
        CalcInput.Pit pit = null;
        if (!pt.isEmpty()) {
            Map<String, Object> pr = GoldenData.map(pt, "prior");
            CalcInput.Prior prior = pr.isEmpty() ? null : new CalcInput.Prior(GoldenData.dec(pr, "taxable"),
                    GoldenData.dec(pr, "insurance"), GoldenData.dec(pr, "otherDeductions"),
                    GoldenData.dec(pr, "withheld"), GoldenData.integer(pr, "runs", 1));
            pit = new CalcInput.Pit(GoldenData.date(pt, "taxMonth"), prior, GoldenData.bool(pt, "shortContract",
                    false), GoldenData.bool(pt, "commitment", false), GoldenData.integer(pt, "employments", 1),
                    GoldenData.integer(pt, "familyClaims", 1));
        }

        List<CalcInput.Deduction> deductions = new ArrayList<>();
        for (Object o : GoldenData.list(in, "deductions")) {
            Map<String, Object> d = GoldenData.map(o);
            String type = GoldenData.str(d, "orderType", "LOAN");
            String code = GoldenData.str(d, "code", "ADVANCE".equals(type) ? KernelCodes.ADVANCE_RECOVERY
                    : KernelCodes.LOAN_RECOVERY);
            deductions.add(new CalcInput.Deduction(GoldenData.str(d, "ref", code), GoldenData.str(d, "source",
                    "LOAN".equals(type) || "ADVANCE".equals(type) ? "LOAN" : "ORDER"), type, code,
                    GoldenData.str(d.get("name")), GoldenData.integer(d, "priority", 0), GoldenData.dec(d, "amount"),
                    GoldenData.dec(d, "pct"), GoldenData.dec(d, "carried"), GoldenData.dec(d, "capPct"),
                    GoldenData.dec(d, "remaining"), GoldenData.bool(d, "settleOnExit", false)));
        }

        Map<String, Object> st = GoldenData.map(in, "settings");
        Map<String, BigDecimal> ot = new LinkedHashMap<>();
        GoldenData.map(st, "otMultiplierPct").forEach((k, v) -> ot.put(k, GoldenData.dec(v)));
        List<String> order = GoldenData.list(st, "deductionOrder").stream().map(GoldenData::str).toList();
        Map<String, Object> nr = GoldenData.map(st, "netPayRounding");
        RoundingRule netRounding = nr.isEmpty() ? null : RoundingRule.of(GoldenData.str(nr.get("mode")),
                GoldenData.dec(nr, "unit"));
        CalcInput.Settings settings = new CalcInput.Settings(ot, order, netRounding);

        return new Built(new CalcInput(period, employee, salaries, attendance, inputs, components, legal, null,
                settings, pit, deductions), formulas);
    }

    private static ComponentDef component(String id, Map<String, Object> c, PayrollCatalog catalog,
            Map<String, FormulaRef> formulas) {
        String code = GoldenData.str(c.get("code"));
        ComponentType type = ComponentType.valueOf(GoldenData.str(c, "type", "ALLOWANCE"));
        String expression = GoldenData.str(c.get("formula"));
        BigDecimal amount = GoldenData.dec(c, "amount");
        CalcMethod method = CalcMethod.valueOf(GoldenData.str(c, "method", expression != null ? "FORMULA"
                : amount != null ? "FIXED" : "MANUAL"));
        vn.yourhrm.shared.expression.CompiledFormula formula = null;
        if (expression != null) {
            CompileResult r = Yfl.compile(expression, PayrollFunctions.SET, catalog, YflType.DECIMAL,
                    Yfl.LANGUAGE_VERSION, Limits.DEFAULT);
            if (!r.ok()) {
                throw new GoldenFormatException(id + ": the formula of " + code + " does not compile: " + r.errors());
            }
            formula = r.formula();
            UUID version = UUID.nameUUIDFromBytes((id + "/" + code).getBytes(StandardCharsets.UTF_8));
            formulas.put(code, new FormulaRef(version, expression, Yfl.LANGUAGE_VERSION));
        }
        Map<String, Object> pm = GoldenData.map(c, "pit");
        TreatmentFlags.Pit pit = new TreatmentFlags.Pit(PitTreatment.valueOf(GoldenData.str(pm, "treatment",
                "TAXABLE")), GoldenData.str(pm.get("capKey")), GoldenData.dec(pm, "capAmount"),
                pm.get("capPeriod") == null ? null : PitCapPeriod.valueOf(GoldenData.str(pm.get("capPeriod"))));
        Set<String> bases = new LinkedHashSet<>();
        GoldenData.list(c, "bases").forEach(b -> bases.add(GoldenData.str(b)));
        for (String b : bases) {
            if (!Set.of("si", "tradeUnion", "thirteenthMonth", "leavePay", "severance", "otRate").contains(b)) {
                throw new GoldenFormatException(id + ": unknown basis " + b + " of " + code);
            }
        }
        Map<String, Object> pr = GoldenData.map(c, "proration");
        boolean prorated = GoldenData.bool(pr, "prorated", false);
        TreatmentFlags.Proration proration = new TreatmentFlags.Proration(prorated,
                prorated ? ProrationBasis.valueOf(GoldenData.str(pr, "basis", "STD_DAYS")) : null,
                pr.get("rule") == null ? null : NonProratedRule.valueOf(GoldenData.str(pr.get("rule"))),
                GoldenData.dec(pr, "thresholdDays"));
        Map<String, Object> gn = GoldenData.map(c, "grossNet");
        TreatmentFlags flags = new TreatmentFlags(pit, new TreatmentFlags.Bases(bases.contains("si"),
                bases.contains("tradeUnion"), bases.contains("thirteenthMonth"), bases.contains("leavePay"),
                bases.contains("severance"), bases.contains("otRate")), proration,
                new TreatmentFlags.GrossNet(GrossNetScope.valueOf(GoldenData.str(gn, "scope", "BOTH")),
                        GoldenData.bool(gn, "netGuaranteed", false)));
        Map<String, Object> rm = GoldenData.map(c, "rounding");
        RoundingRule rounding = rm.isEmpty() ? RoundingRule.DEFAULT : RoundingRule.of(GoldenData.str(rm.get("mode")),
                GoldenData.dec(rm, "unit"));
        boolean inStructure = GoldenData.bool(c, "inStructure", amount != null || expression != null);
        return new ComponentDef(code, GoldenData.str(c, "name", code), type, method, amount, formula, flags, rounding,
                GoldenData.integer(c, "calcOrder", 10), GoldenData.bool(c, "contractAllowance", false), inStructure);
    }
}
