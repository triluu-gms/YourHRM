package vn.yourhrm.payroll.internal.domain.run;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.AttendanceLine;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ComponentDef;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ContractAllowance;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LookupSource;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.VariableInput;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.GrossNetScope;
import vn.yourhrm.payroll.internal.domain.component.NonProratedRule;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.component.ProrationBasis;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;
import vn.yourhrm.payroll.internal.domain.formula.Band;
import vn.yourhrm.payroll.internal.domain.formula.EmployeeAttribute;
import vn.yourhrm.shared.expression.CompiledFormula;

/**
 * The sealed input snapshot of one employment in one calculation of a run (BR-PAY-072, ADR-0009 §2,
 * {@code pay.run_input_snapshot.payload}). It is the complete kernel input as plain canonical data: period, employee
 * facts, salary versions, attendance lines, variable inputs, the resolved components (formula text, flags, rounding),
 * the PIT context of the month and the legal values, lookups and working days <em>the kernel actually read</em>.
 *
 * <p>Legal parameters, lookups and the working-day calendar are functions in {@link CalcInput}; they are sealed by
 * recording every read of a first, recording pass ({@link Recorder}) and served back from the record afterwards
 * ({@link #decode}). The kernel is deterministic (no clock, no I/O, stable order), so the replay issues exactly the
 * same reads; a read missing from the record is the error {@code snapshot-incomplete}, never a fresh lookup. Results
 * of a run are always calculated from the decoded snapshot, and a replay years later recompiles the formulas from
 * their sealed text (NFR-PAY-003).
 */
public final class RunSnapshot {

    public static final String FORMAT = "pay.run-input/1";

    private static final String SEP = "|";
    private static final String KEY_SEP = "\u001f";

    private RunSnapshot() {
    }

    /** A formula as sealed: the published version, its text and language version. */
    public record FormulaRef(UUID versionId, String expression, String languageVersion) {
    }

    /** Compiles a sealed formula (the formula cache of the application, keyed by version id). */
    @FunctionalInterface
    public interface FormulaCompiler {
        CompiledFormula compile(FormulaRef ref);
    }

    // ============================================================================================ recording

    /**
     * Wraps the sources of an assembled input and records each read. Use {@link #input()} for the recording pass, then
     * {@link #encode} the original input with this recorder.
     */
    public static final class Recorder {

        private final CalcInput original;
        private final Map<String, Object> legal = new TreeMap<>();
        private final Set<String> legalMissing = new java.util.TreeSet<>();
        private final Map<String, Object> lookups = new TreeMap<>();
        private final Set<String> lookupsMissing = new java.util.TreeSet<>();
        private final Map<String, List<Band>> bands = new TreeMap<>();
        private final Map<String, Boolean> workingDays = new TreeMap<>();
        private final CalcInput recording;

        public Recorder(CalcInput in) {
            this.original = in;
            LegalSource legalSource = (key, asOf) -> {
                Optional<Object> v = in.legal().value(key, asOf);
                String k = key + SEP + asOf;
                if (v.isPresent()) {
                    legal.put(k, plainNumbers(v.get()));
                } else {
                    legalMissing.add(k);
                }
                return v;
            };
            LookupSource lookupSource = new LookupSource() {
                @Override
                public Optional<Object> lookup(String table, List<String> keys, LocalDate asOf) {
                    Optional<Object> v = in.lookups().lookup(table, keys, asOf);
                    String k = lookupKey(table, keys, asOf);
                    if (v.isPresent()) {
                        lookups.put(k, plainNumbers(v.get()));
                    } else {
                        lookupsMissing.add(k);
                    }
                    return v;
                }

                @Override
                public List<Band> bands(String table, LocalDate asOf) {
                    List<Band> b = in.lookups().bands(table, asOf);
                    bands.put(table + SEP + asOf, List.copyOf(b));
                    return b;
                }
            };
            Predicate<LocalDate> working = d -> {
                boolean w = in.period().workingDay().test(d);
                workingDays.put(d.toString(), w);
                return w;
            };
            CalcInput.Period p = in.period();
            this.recording = new CalcInput(new CalcInput.Period(p.start(), p.end(), p.stdDays(), p.stdHours(), working,
                    p.legalChanges()), in.employee(), in.salaries(), in.attendance(), in.inputs(), in.components(),
                    legalSource, lookupSource, in.settings(), in.pit(), in.deductions(), in.adjustments(),
                    in.interruptions());
        }

        /** The input to calculate the recording pass with. */
        public CalcInput input() {
            return recording;
        }
    }

    // ============================================================================================ encode

    /**
     * The canonical payload of an input whose reads were recorded.
     *
     * @param formulas the sealed formula of each component code that has one
     * @param header   identification and extras of the run (employment, person, sources, notes ...), stored as given
     */
    public static Map<String, Object> encode(Recorder r, Map<String, FormulaRef> formulas,
            Map<String, Object> header) {
        CalcInput in = r.original;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("format", FORMAT);
        if (header != null) {
            m.put("header", header);
        }
        CalcInput.Period p = in.period();
        Map<String, Object> period = new LinkedHashMap<>();
        period.put("start", p.start());
        period.put("end", p.end());
        period.put("stdDays", p.stdDays());
        period.put("stdHours", p.stdHours());
        period.put("legalChanges", p.legalChanges().stream().map(LocalDate::toString).toList());
        period.put("workingDays", new TreeMap<>(r.workingDays));
        m.put("period", period);

        CalcInput.Employee e = in.employee();
        Map<String, Object> emp = new LinkedHashMap<>();
        emp.put("hireDate", e.hireDate());
        emp.put("endDate", e.endDate());
        emp.put("taxResidency", e.taxResidency());
        emp.put("pitMethod", e.pitMethod());
        emp.put("dependants", e.dependants());
        emp.put("familyDeduction", e.familyDeduction());
        emp.put("insured", e.insured().stream().sorted().toList());
        emp.put("minWageRegion", e.minWageRegion());
        Map<String, Object> attrs = new TreeMap<>();
        e.attributes().forEach((k, v) -> attrs.put(k.name(), v));
        emp.put("attributes", attrs);
        emp.put("tradeUnionMember", e.tradeUnionMember());
        emp.put("kpcd", e.kpcd());
        emp.put("oaOdRatePct", e.oaOdRatePct());
        m.put("employee", emp);

        List<Object> salaries = new ArrayList<>();
        for (SalaryTerms s : in.salaries()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("validFrom", s.validFrom());
            x.put("validTo", s.validTo());
            x.put("payBasis", s.payBasis());
            x.put("salaryKind", s.salaryKind());
            x.put("base", s.base());
            x.put("agreedNet", s.agreedNet());
            x.put("siSalary", s.siSalary());
            x.put("probationPct", s.probationPct());
            List<Object> allowances = new ArrayList<>();
            for (ContractAllowance a : s.allowances()) {
                Map<String, Object> y = new LinkedHashMap<>();
                y.put("componentCode", a.componentCode());
                y.put("amount", a.amount());
                y.put("inSiSalary", a.inSiSalary());
                allowances.add(y);
            }
            x.put("allowances", allowances);
            salaries.add(x);
        }
        m.put("salaries", salaries);

        List<Object> att = new ArrayList<>();
        for (AttendanceLine l : in.attendance()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("from", l.from());
            x.put("to", l.to());
            x.put("category", l.category());
            x.put("quantity", l.quantity());
            x.put("precededByDayOt", l.precededByDayOt());
            att.add(x);
        }
        m.put("attendance", att);

        List<Object> inputs = new ArrayList<>();
        for (VariableInput v : in.inputs()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("componentCode", v.componentCode());
            x.put("amount", v.amount());
            x.put("effectiveDate", v.effectiveDate());
            inputs.add(x);
        }
        m.put("inputs", inputs);

        Map<String, Object> comps = new TreeMap<>();
        for (ComponentDef d : in.components().values()) {
            comps.put(d.code(), component(d, formulas == null ? null : formulas.get(d.code())));
        }
        m.put("components", comps);

        Map<String, Object> legal = new LinkedHashMap<>();
        legal.put("values", new TreeMap<>(r.legal));
        legal.put("missing", List.copyOf(r.legalMissing));
        m.put("legal", legal);
        Map<String, Object> lookups = new LinkedHashMap<>();
        lookups.put("values", new TreeMap<>(r.lookups));
        lookups.put("missing", List.copyOf(r.lookupsMissing));
        Map<String, Object> bands = new TreeMap<>();
        r.bands.forEach((k, list) -> bands.put(k, list.stream().map(b -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("from", b.from());
            x.put("to", b.to());
            x.put("rate", b.rate());
            x.put("fixed", b.fixed());
            return (Object) x;
        }).toList()));
        lookups.put("bands", bands);
        m.put("lookups", lookups);

        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("otMultiplierPct", new TreeMap<>(in.settings().otMultiplierPct()));
        settings.put("deductionOrder", in.settings().deductionOrder());
        RoundingRule netRounding = in.settings().netPayRounding();
        if (netRounding != null) { // US-PAY-013, only when configured
            settings.put("netPayRounding", Map.of("mode", netRounding.mode(), "unit", netRounding.unit()));
        }
        CalcInput.NetScope netScope = in.settings().netScope();
        if (netScope != null) { // BR-PAY-021, only when configured
            settings.put("netScope", Map.of("components", new java.util.TreeSet<>(netScope.components()),
                    "source", netScope.source()));
        }
        m.put("settings", settings);
        // loans, advances and deduction orders to recover (US-PAY-089..092), in the assembled order
        m.put("deductions", in.deductions().stream().map(d -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("ref", d.ref());
            x.put("source", d.source());
            x.put("orderType", d.orderType());
            x.put("componentCode", d.componentCode());
            x.put("name", d.name());
            x.put("priority", d.priority());
            x.put("amount", d.amount());
            x.put("pct", d.pct());
            x.put("carried", d.carried());
            x.put("capPct", d.capPct());
            x.put("remaining", d.remaining());
            x.put("settleOnExit", d.settleOnExit());
            return (Object) x;
        }).toList());

        // retro deltas and final-settlement items (US-PAY-086/087); omitted when none (older snapshots replay)
        if (!in.adjustments().isEmpty()) {
            m.put("adjustments", in.adjustments().stream().map(a -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("code", a.code());
                x.put("name", a.name());
                x.put("kind", a.kind());
                x.put("detail", a.detail());
                x.put("from", a.from());
                x.put("to", a.to());
                x.put("amount", a.amount());
                x.put("taxable", a.taxable());
                x.put("exempt", a.exempt());
                return (Object) x;
            }).toList());
        }

        // contract suspensions and temporary transfers (US-PAY-053); omitted when none
        if (!in.interruptions().isEmpty()) {
            m.put("interruptions", in.interruptions().stream().map(i -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("kind", i.kind());
                x.put("from", i.from());
                x.put("to", i.to());
                x.put("previousWage", i.previousWage());
                x.put("protectedUntil", i.protectedUntil());
                x.put("floorPct", i.floorPct());
                x.put("notBelowMinimum", i.notBelowMinimum());
                return (Object) x;
            }).toList());
        }

        CalcInput.Pit pit = in.pit();
        Map<String, Object> px = new LinkedHashMap<>();
        px.put("taxMonth", pit.taxMonth());
        Map<String, Object> prior = new LinkedHashMap<>();
        prior.put("taxable", pit.prior().taxable());
        prior.put("insurance", pit.prior().insurance());
        prior.put("otherDeductions", pit.prior().otherDeductions());
        prior.put("withheld", pit.prior().withheld());
        prior.put("runs", pit.prior().runs());
        px.put("prior", prior);
        px.put("shortContract", pit.shortContract());
        px.put("commitment", pit.commitment());
        px.put("employments", pit.employments());
        px.put("familyClaims", pit.familyClaims());
        m.put("pit", px);
        @SuppressWarnings("unchecked")
        Map<String, Object> canonical = (Map<String, Object>) CanonicalJson.normalise(m);
        return canonical;
    }

    /** Canonical JSON text of a payload and its hash. */
    public record Sealed(String json, String sha256) {
    }

    public static Sealed seal(Map<String, Object> payload) {
        String json = CanonicalJson.write(payload);
        return new Sealed(json, CanonicalJson.sha256Hex(json));
    }

    private static Map<String, Object> component(ComponentDef d, FormulaRef f) {
        Map<String, Object> x = new LinkedHashMap<>();
        x.put("code", d.code());
        x.put("name", d.name());
        x.put("type", d.type());
        x.put("method", d.method());
        x.put("defaultAmount", d.defaultAmount());
        if (d.formula() != null) {
            if (f == null) {
                throw new IllegalStateException("The formula of " + d.code() + " is not sealed");
            }
            Map<String, Object> fx = new LinkedHashMap<>();
            fx.put("versionId", f.versionId());
            fx.put("expression", f.expression());
            fx.put("languageVersion", f.languageVersion());
            x.put("formula", fx);
        }
        TreatmentFlags t = d.flags();
        Map<String, Object> pit = new LinkedHashMap<>();
        pit.put("treatment", t.pit().treatment());
        pit.put("capParamKey", t.pit().capParamKey());
        pit.put("capAmount", t.pit().capAmount());
        pit.put("capPeriod", t.pit().capPeriod());
        Map<String, Object> bases = new LinkedHashMap<>();
        bases.put("si", t.bases().si());
        bases.put("tradeUnion", t.bases().tradeUnion());
        bases.put("thirteenthMonth", t.bases().thirteenthMonth());
        bases.put("leavePay", t.bases().leavePay());
        bases.put("severance", t.bases().severance());
        bases.put("otRate", t.bases().otRate());
        Map<String, Object> pr = new LinkedHashMap<>();
        pr.put("prorated", t.proration().prorated());
        pr.put("basis", t.proration().basis());
        pr.put("nonProratedRule", t.proration().nonProratedRule());
        pr.put("thresholdDays", t.proration().thresholdDays());
        Map<String, Object> gn = new LinkedHashMap<>();
        gn.put("scope", t.grossNet().scope());
        gn.put("netGuaranteed", t.grossNet().netGuaranteed());
        x.put("flags", Map.of("pit", pit, "bases", bases, "proration", pr, "grossNet", gn));
        x.put("rounding", Map.of("mode", d.rounding().mode(), "unit", d.rounding().unit()));
        x.put("calcOrder", d.calcOrder());
        x.put("contractAllowance", d.contractAllowance());
        x.put("inStructure", d.inStructure());
        return x;
    }

    // ============================================================================================ decode

    /** The kernel input of a payload; reads outside the record fail with {@code snapshot-incomplete}. */
    @SuppressWarnings("unchecked")
    public static CalcInput decode(Map<String, Object> m, FormulaCompiler compiler) {
        if (!FORMAT.equals(m.get("format"))) {
            throw new CalcError("snapshot-format", "Unknown input snapshot format " + m.get("format"));
        }
        Map<String, Object> period = map(m.get("period"));
        Map<String, Object> wd = map(period.get("workingDays"));
        Predicate<LocalDate> working = d -> {
            Object v = wd.get(d.toString());
            if (v == null) {
                throw incomplete("working day " + d);
            }
            return Boolean.TRUE.equals(v);
        };
        CalcInput.Period p = new CalcInput.Period(date(period.get("start")), date(period.get("end")),
                dec(period.get("stdDays")), dec(period.get("stdHours")), working,
                list(period.get("legalChanges")).stream().map(RunSnapshot::date).toList());

        Map<String, Object> e = map(m.get("employee"));
        Map<EmployeeAttribute, Object> attrs = new LinkedHashMap<>();
        map(e.get("attributes")).forEach((k, v) -> {
            EmployeeAttribute a = EmployeeAttribute.valueOf(k);
            attrs.put(a, switch (a.type()) {
                case DATE -> date(v);
                case DECIMAL, INTEGER -> dec(v);
                case BOOLEAN -> Boolean.valueOf(String.valueOf(v));
                default -> String.valueOf(v);
            });
        });
        Set<String> insured = new LinkedHashSet<>();
        list(e.get("insured")).forEach(x -> insured.add(String.valueOf(x)));
        CalcInput.Employee emp = new CalcInput.Employee(date(e.get("hireDate")), date(e.get("endDate")),
                str(e.get("taxResidency")), str(e.get("pitMethod")), integer(e.get("dependants")),
                bool(e.get("familyDeduction")), insured, str(e.get("minWageRegion")), attrs,
                bool(e.get("tradeUnionMember")), bool(e.get("kpcd")), dec(e.get("oaOdRatePct")));

        List<SalaryTerms> salaries = new ArrayList<>();
        for (Object o : list(m.get("salaries"))) {
            Map<String, Object> s = map(o);
            List<ContractAllowance> allowances = new ArrayList<>();
            for (Object a : list(s.get("allowances"))) {
                Map<String, Object> x = map(a);
                allowances.add(new ContractAllowance(str(x.get("componentCode")), dec(x.get("amount")),
                        bool(x.get("inSiSalary"))));
            }
            salaries.add(new SalaryTerms(date(s.get("validFrom")), date(s.get("validTo")), str(s.get("payBasis")),
                    str(s.get("salaryKind")), dec(s.get("base")), dec(s.get("agreedNet")), dec(s.get("siSalary")),
                    dec(s.get("probationPct")), allowances));
        }
        List<AttendanceLine> att = new ArrayList<>();
        for (Object o : list(m.get("attendance"))) {
            Map<String, Object> x = map(o);
            att.add(new AttendanceLine(date(x.get("from")), date(x.get("to")), str(x.get("category")),
                    dec(x.get("quantity")), bool(x.get("precededByDayOt"))));
        }
        List<VariableInput> inputs = new ArrayList<>();
        for (Object o : list(m.get("inputs"))) {
            Map<String, Object> x = map(o);
            inputs.add(new VariableInput(str(x.get("componentCode")), dec(x.get("amount")),
                    date(x.get("effectiveDate"))));
        }
        Map<String, ComponentDef> comps = new LinkedHashMap<>();
        map(m.get("components")).forEach((code, o) -> comps.put(code, component(map(o), compiler)));

        Map<String, Object> legal = map(m.get("legal"));
        Map<String, Object> legalValues = map(legal.get("values"));
        Set<String> legalMissing = new java.util.HashSet<>();
        list(legal.get("missing")).forEach(x -> legalMissing.add(String.valueOf(x)));
        LegalSource legalSource = (key, asOf) -> {
            String k = key + SEP + asOf;
            Object v = legalValues.get(k);
            if (v != null) {
                return Optional.of(v);
            }
            if (legalMissing.contains(k)) {
                return Optional.empty();
            }
            throw incomplete("legal parameter " + k);
        };
        Map<String, Object> lk = map(m.get("lookups"));
        Map<String, Object> lookupValues = map(lk.get("values"));
        Set<String> lookupMissing = new java.util.HashSet<>();
        list(lk.get("missing")).forEach(x -> lookupMissing.add(String.valueOf(x)));
        Map<String, Object> bandValues = map(lk.get("bands"));
        LookupSource lookups = new LookupSource() {
            @Override
            public Optional<Object> lookup(String table, List<String> keys, LocalDate asOf) {
                String k = lookupKey(table, keys, asOf);
                Object v = lookupValues.get(k);
                if (v != null) {
                    return Optional.of(v);
                }
                if (lookupMissing.contains(k)) {
                    return Optional.empty();
                }
                throw incomplete("lookup " + table);
            }

            @Override
            public List<Band> bands(String table, LocalDate asOf) {
                Object v = bandValues.get(table + SEP + asOf);
                if (v == null) {
                    throw incomplete("band table " + table);
                }
                return list(v).stream().map(o -> {
                    Map<String, Object> x = map(o);
                    return new Band(dec(x.get("from")), dec(x.get("to")), dec(x.get("rate")), dec(x.get("fixed")));
                }).toList();
            }
        };
        Map<String, BigDecimal> ot = new LinkedHashMap<>();
        map(map(m.get("settings")).get("otMultiplierPct")).forEach((k, v) -> ot.put(k, dec(v)));

        Map<String, Object> px = map(m.get("pit"));
        Map<String, Object> prior = map(px.get("prior"));
        CalcInput.Pit pit = new CalcInput.Pit(date(px.get("taxMonth")),
                new CalcInput.Prior(dec(prior.get("taxable")), dec(prior.get("insurance")),
                        dec(prior.get("otherDeductions")), dec(prior.get("withheld")), integer(prior.get("runs"))),
                bool(px.get("shortContract")), bool(px.get("commitment")), integer(px.get("employments")),
                integer(px.get("familyClaims")));
        List<String> order = list(map(m.get("settings")).get("deductionOrder")).stream().map(String::valueOf)
                .toList();
        Object nr = map(m.get("settings")).get("netPayRounding");
        RoundingRule netRounding = nr == null ? null
                : new RoundingRule(str(map(nr).get("mode")), dec(map(nr).get("unit")));
        Object ns = map(m.get("settings")).get("netScope");
        CalcInput.NetScope netScope = ns == null ? null : new CalcInput.NetScope(list(map(ns).get("components"))
                .stream().map(String::valueOf).collect(java.util.stream.Collectors.toSet()), str(map(ns).get("source")));
        List<CalcInput.Deduction> deductions = list(m.get("deductions")).stream().map(o -> {
            Map<String, Object> x = map(o);
            return new CalcInput.Deduction(str(x.get("ref")), str(x.get("source")), str(x.get("orderType")),
                    str(x.get("componentCode")), str(x.get("name")), integer(x.get("priority")), dec(x.get("amount")),
                    dec(x.get("pct")), dec(x.get("carried")), dec(x.get("capPct")), dec(x.get("remaining")),
                    bool(x.get("settleOnExit")));
        }).toList();
        List<CalcInput.Adjustment> adjustments = list(m.get("adjustments")).stream().map(o -> {
            Map<String, Object> x = map(o);
            return new CalcInput.Adjustment(str(x.get("code")), str(x.get("name")), str(x.get("kind")),
                    str(x.get("detail")), x.get("from") == null ? null : LocalDate.parse(x.get("from").toString()),
                    x.get("to") == null ? null : LocalDate.parse(x.get("to").toString()), dec(x.get("amount")),
                    dec(x.get("taxable")), dec(x.get("exempt")));
        }).toList();
        List<CalcInput.Interruption> interruptions = list(m.get("interruptions")).stream().map(o -> {
            Map<String, Object> x = map(o);
            return new CalcInput.Interruption(str(x.get("kind")), date(x.get("from")), date(x.get("to")),
                    dec(x.get("previousWage")), date(x.get("protectedUntil")), dec(x.get("floorPct")),
                    bool(x.get("notBelowMinimum")));
        }).toList();
        return new CalcInput(p, emp, salaries, att, inputs, comps, legalSource, lookups,
                new CalcInput.Settings(ot, order, netRounding, netScope), pit, deductions, adjustments, interruptions);
    }

    private static ComponentDef component(Map<String, Object> x, FormulaCompiler compiler) {
        CompiledFormula f = null;
        if (x.get("formula") != null) {
            Map<String, Object> fx = map(x.get("formula"));
            f = compiler.compile(new FormulaRef(UUID.fromString(str(fx.get("versionId"))), str(fx.get("expression")),
                    str(fx.get("languageVersion"))));
        }
        Map<String, Object> flags = map(x.get("flags"));
        Map<String, Object> pit = map(flags.get("pit"));
        Map<String, Object> bases = map(flags.get("bases"));
        Map<String, Object> pr = map(flags.get("proration"));
        Map<String, Object> gn = map(flags.get("grossNet"));
        TreatmentFlags t = new TreatmentFlags(
                new TreatmentFlags.Pit(PitTreatment.valueOf(str(pit.get("treatment"))), str(pit.get("capParamKey")),
                        dec(pit.get("capAmount")), pit.get("capPeriod") == null ? null
                                : PitCapPeriod.valueOf(str(pit.get("capPeriod")))),
                new TreatmentFlags.Bases(bool(bases.get("si")), bool(bases.get("tradeUnion")),
                        bool(bases.get("thirteenthMonth")), bool(bases.get("leavePay")), bool(bases.get("severance")),
                        bool(bases.get("otRate"))),
                new TreatmentFlags.Proration(bool(pr.get("prorated")), pr.get("basis") == null ? null
                        : ProrationBasis.valueOf(str(pr.get("basis"))), pr.get("nonProratedRule") == null ? null
                        : NonProratedRule.valueOf(str(pr.get("nonProratedRule"))), dec(pr.get("thresholdDays"))),
                new TreatmentFlags.GrossNet(GrossNetScope.valueOf(str(gn.get("scope"))),
                        bool(gn.get("netGuaranteed"))));
        Map<String, Object> rounding = map(x.get("rounding"));
        return new ComponentDef(str(x.get("code")), str(x.get("name")), ComponentType.valueOf(str(x.get("type"))),
                CalcMethod.valueOf(str(x.get("method"))), dec(x.get("defaultAmount")), f, t,
                new RoundingRule(str(rounding.get("mode")), dec(rounding.get("unit"))), integer(x.get("calcOrder")),
                bool(x.get("contractAllowance")), bool(x.get("inStructure")));
    }

    // ============================================================================================ helpers

    static String lookupKey(String table, List<String> keys, LocalDate asOf) {
        return table + SEP + String.join(KEY_SEP, keys) + SEP + asOf;
    }

    private static CalcError incomplete(String what) {
        return new CalcError("snapshot-incomplete", "The input snapshot has no " + what);
    }

    /** Numbers as exact decimals (a legal value parsed as a binary number is never kept as one). */
    static Object plainNumbers(Object v) {
        if (v instanceof BigDecimal) {
            return v;
        }
        if (v instanceof Number n) {
            return new BigDecimal(n.toString());
        }
        if (v instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, x) -> out.put(String.valueOf(k), plainNumbers(x)));
            return out;
        }
        if (v instanceof List<?> list) {
            return list.stream().map(RunSnapshot::plainNumbers).toList();
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return o == null ? Map.of() : (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        return o == null ? List.of() : (List<Object>) o;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static LocalDate date(Object o) {
        return o == null ? null : LocalDate.parse(String.valueOf(o));
    }

    private static BigDecimal dec(Object o) {
        return o == null ? null : o instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(o));
    }

    private static boolean bool(Object o) {
        return o != null && Boolean.parseBoolean(String.valueOf(o));
    }

    private static int integer(Object o) {
        return o == null ? 0 : new BigDecimal(String.valueOf(o)).intValueExact();
    }
}
