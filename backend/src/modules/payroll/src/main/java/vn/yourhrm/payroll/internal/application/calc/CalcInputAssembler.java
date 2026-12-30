package vn.yourhrm.payroll.internal.application.calc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.AttendanceResults;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.core.api.MinWageRegions;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.payroll.internal.application.formula.CompiledFormulaCache;
import vn.yourhrm.payroll.internal.application.formula.PayrollCatalogService;
import vn.yourhrm.payroll.internal.application.paygroup.LegalEntityWorkingDays;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService.LineView;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.AttendanceLine;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ComponentDef;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ContractAllowance;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LookupSource;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.fx.FxRules;
import vn.yourhrm.payroll.internal.application.fx.FxService;
import vn.yourhrm.payroll.internal.domain.run.RunChecks;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.VariableInput;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.formula.Band;
import vn.yourhrm.payroll.internal.domain.formula.EmployeeAttribute;
import vn.yourhrm.payroll.internal.domain.formula.PayrollFunctions;
import vn.yourhrm.payroll.internal.domain.lookup.LookupRow;
import vn.yourhrm.payroll.internal.domain.paygroup.StdDayMethod;
import vn.yourhrm.payroll.internal.domain.pit.ContractTerms;
import vn.yourhrm.payroll.internal.domain.run.RunSnapshot;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore.ComponentRow;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore.VersionRow;
import vn.yourhrm.payroll.internal.infra.formula.FormulaStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.SalaryVersion;
import vn.yourhrm.payroll.internal.infra.input.VariableInputStore;
import vn.yourhrm.payroll.internal.infra.lookup.LookupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.PeriodRow;
import vn.yourhrm.payroll.internal.infra.pit.PitStore;
import vn.yourhrm.people.api.EmployeeDirectory;
import vn.yourhrm.people.api.EmployeeDirectory.EmployeeSnapshot;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.expression.CompiledFormula;
import vn.yourhrm.shared.expression.YflType;

/**
 * Builds the kernel input of one employment and one pay period from Payroll's own data (US-PAY-022/023): the People
 * projection ({@code employee_pay_profile}, {@code ext_hr_salary}, dependant claims, insurance participation), the
 * current Attendance Result (pointer {@code ext_att_result}, lines through T&amp;A's API), the variable inputs, the
 * component catalogue in force with the employee's resolved salary structure, compiled formulas, legal values (LPS,
 * with the days they change inside the period) and lookup tables. Must run inside a Payroll transaction.
 *
 * <p>Simulation defaults where the projection has nothing yet (each reported as a note): no insurance participation
 * known = SI, HI, UI and OA_OD; no residency = RESIDENT; no PIT-primary record = the family deduction applies when the
 * person has a single employment.
 */
@Component
public class CalcInputAssembler {

    private static final Set<String> DEFAULT_INSURED = Set.of("SI", "HI", "UI", "OA_OD");
    private static final String NORMAL_HOURS_DAY = "LABOUR.NORMAL_HOURS.MAX_DAY";

    /**
     * An assembled input and what it was built from. {@code probationPayAfterEnd}: the last probation day (People's
     * contract) when a salary version paid in the period still carries a probation % after it, else null
     * (BR-PAY-022/024, decision PPL-Q1).
     */
    public record Assembled(CalcInput input, UUID legalEntityId, UUID attResultId, Integer attResultVersion,
            List<UUID> salaryRecordIds, List<String> notes, Map<String, RunSnapshot.FormulaRef> formulas,
            List<UUID> variableInputIds, boolean insuranceKnown, UUID costCentreId, LocalDate probationPayAfterEnd,
            List<FxRules.Applied> fx) {

        public Assembled {
            fx = fx == null ? List.of() : List.copyOf(fx);
        }
    }

    /**
     * What a payroll run reads (US-PAY-027/029): the variable inputs of its run type, whether only those are paid
     * (off-cycle, bonus and correction runs: no salary, no attendance, no insurance), and the attendance version the
     * run pinned for an employment ({@code null} function = the current one; a {@code null} result = none).
     */
    public record RunScope(String inputRunType, boolean inputsOnly,
            java.util.function.Function<UUID, ProjectionStore.AttResult> attendance, Set<String> enabledComponents) {

        public static final RunScope SIMULATION = new RunScope("REGULAR", false, null);

        public RunScope(String inputRunType, boolean inputsOnly,
                java.util.function.Function<UUID, ProjectionStore.AttResult> attendance) {
            this(inputRunType, inputsOnly, attendance, null);
        }

        /** US-PAY-084 (P14-01): an inputs-only run that calculates the components it enables. */
        boolean enables() {
            return inputsOnly && enabledComponents != null && !enabledComponents.isEmpty();
        }
    }

    /**
     * How the run places its PIT (BR-PAY-052): the tax month is the pay date's month (PAYMENT_MONTH, default) or the
     * period month (ACCRUAL_MONTH); {@code runId} is left out of the month-cumulative base of earlier runs.
     */
    public record PitOptions(String monthMode, UUID runId, UUID replacesRegularOfPeriodId) {

        public static final PitOptions SIMULATION = new PitOptions("PAYMENT_MONTH", null);

        public PitOptions(String monthMode, UUID runId) {
            this(monthMode, runId, null);
        }

        /**
         * A simulation standing in for the REGULAR run of {@code payPeriodId} (FE-BUG-024): that run's frozen PIT rows
         * are left out of the month-cumulative base, so the employee is not counted twice.
         */
        public static PitOptions simulationReplacing(UUID payPeriodId) {
            return new PitOptions("PAYMENT_MONTH", null, payPeriodId);
        }

        LocalDate taxMonth(PeriodRow period) {
            LocalDate m = "ACCRUAL_MONTH".equals(monthMode) || period.payDate() == null ? period.periodMonth()
                    : period.payDate();
            return (m == null ? period.periodEnd() : m).withDayOfMonth(1);
        }
    }

    /** What-if values of a simulation; null members keep the projected data. */
    public record Overrides(List<SalaryTerms> salaries, List<AttendanceLine> attendance, List<VariableInput> inputs,
            boolean ignoreTimesheet) {
    }

    private final ProjectionStore projections;
    private final VariableInputStore inputs;
    private final ComponentStore components;
    private final FormulaStore formulas;
    private final CompiledFormulaCache compiled;
    private final PayrollCatalogService catalogs;
    private final LookupStore lookups;
    private final SalaryStructureService structures;
    private final LegalEntityWorkingDays workingDays;
    private final ObjectProvider<LegalParameters> legalParameters;
    private final ObjectProvider<AttendanceResults> attendanceResults;
    private final ObjectProvider<MinWageRegions> regions;
    private final ObjectProvider<EmployeeDirectory> directory;
    private final ObjectProvider<Settings> settings;
    private final ObjectProvider<LegalEntityProfiles> profiles;
    private final vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService scales;
    private final PitStore pit;
    private final vn.yourhrm.payroll.internal.application.loan.RecoverySource recoveries;
    // Dev1 pay-p2: BR-PAY-021 net scope, BR-PAY-013 foreign currency; setter-injected (one touch point)
    private vn.yourhrm.payroll.internal.application.netscope.NetScopeService netScopes;
    private FxService fx;

    @org.springframework.beans.factory.annotation.Autowired
    void dev1PayP2(vn.yourhrm.payroll.internal.application.netscope.NetScopeService netScopes, FxService fx) {
        this.netScopes = netScopes;
        this.fx = fx;
    }

    CalcInputAssembler(ProjectionStore projections, VariableInputStore inputs, ComponentStore components,
            FormulaStore formulas, CompiledFormulaCache compiled, PayrollCatalogService catalogs, LookupStore lookups,
            SalaryStructureService structures, LegalEntityWorkingDays workingDays,
            ObjectProvider<LegalParameters> legalParameters, ObjectProvider<AttendanceResults> attendanceResults,
            ObjectProvider<MinWageRegions> regions, ObjectProvider<EmployeeDirectory> directory,
            ObjectProvider<Settings> settings,
            vn.yourhrm.payroll.internal.application.compensation.CompensationCatalogueService scales,
            ObjectProvider<LegalEntityProfiles> profiles, PitStore pit,
            vn.yourhrm.payroll.internal.application.loan.RecoverySource recoveries) {
        this.recoveries = recoveries;
        this.projections = projections;
        this.inputs = inputs;
        this.components = components;
        this.formulas = formulas;
        this.compiled = compiled;
        this.catalogs = catalogs;
        this.lookups = lookups;
        this.structures = structures;
        this.workingDays = workingDays;
        this.legalParameters = legalParameters;
        this.attendanceResults = attendanceResults;
        this.regions = regions;
        this.directory = directory;
        this.settings = settings;
        this.scales = scales;
        this.profiles = profiles;
        this.pit = pit;
    }

    public Assembled assemble(ProfileRow profile, PeriodRow period, Overrides overrides) {
        return assemble(profile, period, overrides, PitOptions.SIMULATION);
    }

    public Assembled assemble(ProfileRow profile, PeriodRow period, Overrides overrides, PitOptions pitOptions) {
        return assemble(profile, period, overrides, pitOptions, RunScope.SIMULATION);
    }

    public Assembled assemble(ProfileRow profile, PeriodRow period, Overrides overrides, PitOptions pitOptions,
            RunScope runScope) {
        RunScope scope = runScope == null ? RunScope.SIMULATION : runScope;
        List<String> notes = new ArrayList<>();
        LocalDate start = period.periodStart();
        LocalDate end = period.periodEnd();
        UUID le = profile.legalEntityId();
        UUID emp = profile.employmentId();

        // salary versions
        List<SalaryTerms> salaries;
        List<UUID> salaryIds = new ArrayList<>();
        // the agreed salary formulas of an off-cycle run read (EMP("AGREED_SALARY"), P14-01); never paid there
        List<SalaryTerms> agreed = new ArrayList<>();
        // BR-PAY-013 (Dev1 pay-p2): foreign-currency versions in VND at the policy's Core rate; the rates used
        List<FxRules.Applied> fxApplied = new ArrayList<>();
        if (scope.inputsOnly()) {
            salaries = new ArrayList<>();
            if (scope.enables()) {
                for (SalaryVersion v : vnd(le, period, projections.salaries(emp, start, end), fxApplied)) {
                    salaryIds.add(v.salaryRecordId());
                    agreed.add(terms(v));
                }
            }
        } else if (overrides != null && overrides.salaries() != null) {
            salaries = overrides.salaries();
            notes.add("salary-overridden");
        } else {
            salaries = new ArrayList<>();
            for (SalaryVersion v : vnd(le, period, projections.salaries(emp, start, end), fxApplied)) {
                salaryIds.add(v.salaryRecordId());
                salaries.add(terms(v));
            }
        }

        // attendance
        List<AttendanceLine> att = new ArrayList<>();
        UUID resultId = null;
        Integer resultVersion = null;
        BigDecimal attStdDays = null;
        BigDecimal attStdHours = null;
        if (scope.inputsOnly()) {
            notes.add("inputs-only-run: no attendance");
        } else if (overrides != null && overrides.attendance() != null) {
            att.addAll(overrides.attendance());
            notes.add("attendance-overridden");
        } else if (overrides == null || !overrides.ignoreTimesheet()) {
            List<ProjectionStore.AttResult> current;
            if (scope.attendance() != null) {
                ProjectionStore.AttResult pinned = scope.attendance().apply(emp);
                current = pinned == null ? List.of() : List.of(pinned);
            } else {
                current = projections.currentAttResults(period.payGroupId(), start, emp);
            }
            AttendanceResults api = attendanceResults.getIfAvailable();
            if (!current.isEmpty() && api != null) {
                ProjectionStore.AttResult r = current.getFirst();
                resultId = r.attResultId();
                resultVersion = r.resultVersion();
                for (AttendanceResults.Line l : api.lines(r.attResultId())) {
                    if (!emp.equals(l.employmentId()) || l.retro()) {
                        continue;
                    }
                    if ("STD_DAYS".equals(l.category()) && l.periodQuantity() != null) {
                        attStdDays = l.periodQuantity();
                    } else if ("STD_HOURS".equals(l.category()) && l.periodQuantity() != null) {
                        attStdHours = l.periodQuantity();
                    }
                    att.add(new AttendanceLine(l.segmentFrom(), l.segmentTo(), l.category(), l.quantity(),
                            l.precededByDayOt()));
                }
            } else {
                notes.add("no-attendance-result: full attendance assumed");
            }
        }

        // standard days / hours by the pay group's method (BR-PAY-009)
        var wd = workingDays.between(le, start.minusDays(1), end.plusDays(1));
        BigDecimal stdDays = switch (period.stdDayMethod()) {
            case FIXED_DAYS -> period.stdDayValue();
            case CALENDAR_DAYS -> BigDecimal.valueOf(ChronoUnit.DAYS.between(start, end) + 1);
            case SCHEDULE_DAYS -> attStdDays != null ? attStdDays : countWorking(wd, start, end);
            case FIXED_HOURS -> null;
        };
        BigDecimal stdHours = attStdHours;
        Optional<BigDecimal> hoursPerDay = legal(le, NORMAL_HOURS_DAY, start).map(CalcInputAssembler::decimal);
        if (period.stdDayMethod() == StdDayMethod.FIXED_HOURS) {
            stdHours = period.stdDayValue();
            stdDays = hoursPerDay.map(h -> period.stdDayValue().divide(h, 6, RoundingMode.HALF_UP))
                    .orElse(countWorking(wd, start, end));
        }
        if (stdHours == null && stdDays != null && hoursPerDay.isPresent()) {
            stdHours = stdDays.multiply(hoursPerDay.get());
        }

        // employee facts
        Set<String> insured = new LinkedHashSet<>();
        List<ProjectionStore.Participation> parts = projections.participations(emp, start, end);
        boolean insuranceKnown = !parts.isEmpty();
        if (scope.inputsOnly()) {
            notes.add("inputs-only-run: no compulsory insurance");
        } else if (parts.isEmpty()) {
            insured.addAll(DEFAULT_INSURED);
            notes.add("insurance-participation-unknown: SI, HI, UI and OA_OD assumed");
        } else {
            parts.stream().filter(p -> "PARTICIPATING".equals(p.status()))
                    .forEach(p -> insured.add(p.insuranceType()));
        }
        String residency = profile.taxResidency() == null ? "RESIDENT" : profile.taxResidency();
        if (profile.taxResidency() == null) {
            notes.add("tax-residency-unknown: RESIDENT assumed");
        }
        PitOptions po = pitOptions == null ? PitOptions.SIMULATION : pitOptions;
        LocalDate taxMonth = po.taxMonth(period);
        LocalDate taxMonthEnd = taxMonth.plusMonths(1).minusDays(1);
        if (profile.taxResidencyFrom() != null && profile.taxResidencyFrom().isAfter(taxMonthEnd)) {
            notes.add("tax-residency-changed-later: the current status from " + profile.taxResidencyFrom()
                    + " is used");
        }
        boolean family = familyDeduction(profile, taxMonthEnd);
        // US-PAY-073: dependants whose registration covers the tax month
        int dependants = projections.dependantCount(emp, taxMonth);
        Optional<EmployeeSnapshot> snap = snapshot(emp, end);
        UUID location = snap.map(EmployeeSnapshot::primaryAssignment).map(a -> a.locationId()).orElse(null);
        String region = region(le, location, end);
        Map<EmployeeAttribute, Object> attrs = attributes(profile, agreed.isEmpty() ? salaries : agreed, snap,
                dependants, residency);

        BigDecimal oaOd = profiles.getIfAvailable() == null ? null : profiles.getIfAvailable().asOf(le, end)
                .map(LegalEntityProfiles.Profile::oaOdRate).map(r -> r.movePointRight(2)).orElse(null);
        CalcInput.Employee employee = new CalcInput.Employee(profile.hireDate(), profile.endDate(), residency, null,
                dependants, family, insured, region, attrs, profile.tradeUnionMember() && !scope.inputsOnly(),
                !scope.inputsOnly() && kpcd(le, end), oaOd);
        CalcInput.Pit pitContext = pitContext(profile, snap, taxMonth, taxMonthEnd, po, notes);

        // components: the catalogue in force, the resolved structure, the contract allowances and inputs
        Map<String, RunSnapshot.FormulaRef> formulaRefs = new HashMap<>();
        Map<String, ComponentDef> defs = components(criteria(profile, snap, period.payGroupId()), salaries, start,
                end, notes, formulaRefs);

        // variable inputs
        List<VariableInput> vis = new ArrayList<>();
        List<UUID> inputIds = new ArrayList<>();
        if (overrides != null && overrides.inputs() != null) {
            vis.addAll(overrides.inputs());
        }
        for (VariableInputStore.ActiveInput a : inputs.active(period.id(), emp, scope.inputRunType())) {
            if (scope.enables() && !scope.enabledComponents().contains(a.componentCode())) {
                notes.add("input-not-enabled: " + a.componentCode() + " is left for another run");
                continue;
            }
            vis.add(new VariableInput(a.componentCode(), a.value(), a.effectiveDate()));
            inputIds.add(a.id());
        }
        if (scope.enables()) {
            // US-PAY-084: the enabled components are calculated (formula / amount) like structure lines
            Set<String> paid = new HashSet<>(scope.enabledComponents());
            vis.forEach(v -> paid.add(v.componentCode()));
            defs.keySet().retainAll(paid);
            formulaRefs.keySet().retainAll(paid);
            for (String code : scope.enabledComponents()) {
                ComponentDef d = defs.get(code);
                if (d == null) {
                    notes.add("enabled-component-not-in-force: " + code);
                } else if (!d.inStructure()) {
                    defs.put(code, new ComponentDef(d.code(), d.name(), d.type(), d.method(), d.defaultAmount(),
                            d.formula(), d.flags(), d.rounding(), d.calcOrder(), d.contractAllowance(), true));
                }
            }
        } else if (scope.inputsOnly()) {
            // only the components the run pays: formulas and fixed amounts of the structure are regular pay
            Set<String> paid = new HashSet<>();
            vis.forEach(v -> paid.add(v.componentCode()));
            defs.keySet().retainAll(paid);
            formulaRefs.keySet().retainAll(paid);
        }

        // legal values and their changes inside the period
        Map<String, Optional<Object>> cache = new HashMap<>();
        CalcInput.LegalSource legal = (key, asOf) -> cache.computeIfAbsent(key + "|" + asOf, k -> legal(le, key,
                asOf));
        Set<String> keys = new TreeSet<>(PayrollLegalKeys.REQUIRED);
        defs.values().forEach(d -> {
            if (d.formula() != null) {
                d.formula().dependencies().stream().filter(x -> PayrollFunctions.PARAM.equals(x.kind()))
                        .forEach(x -> keys.add(x.code()));
            }
            if (d.flags().pit().capParamKey() != null) {
                keys.add(d.flags().pit().capParamKey());
            }
        });
        // loans, advances and deduction orders (BR-PAY-091..093)
        List<CalcInput.Deduction> deductions = recoveries.deductions(emp,
                period.periodMonth() == null ? start : period.periodMonth());
        if (deductions.stream().anyMatch(d -> "DAMAGE_COMPENSATION".equals(d.orderType()))) {
            keys.add(PayrollLegalKeys.DEDUCTION_DAMAGE_CAP_PCT);
        }
        List<LocalDate> changes = changes(legal, keys, start, end);

        Map<String, BigDecimal> ot = otMultipliers(le, end);
        CalcInput.Period p = new CalcInput.Period(start, end, stdDays, stdHours, wd::isWorkingDay, changes);
        // BR-PAY-021 (Dev1 pay-p2): a configured net scope of NET employees; none = the fixed Phase 1 scope
        CalcInput.NetScope netScope = salaries.stream().anyMatch(SalaryTerms::net)
                ? netScopes.resolve(period.payGroupId(), emp, end).orElse(null) : null;
        CalcInput in = new CalcInput(p, employee, salaries, att, vis, defs, legal, lookupSource(),
                new CalcInput.Settings(ot, deductionOrder(le, end), netPayRounding(le, end), netScope), pitContext,
                deductions);
        if (!scope.inputsOnly()) {
            List<CalcInput.Interruption> interruptions = interruptions(le, emp, start, end, notes);
            if (!interruptions.isEmpty()) {
                in = in.withInterruptions(interruptions);
            }
        }
        // FE-BUG-029: the primary assignment's default cost centre at the period end (GL export, BR-PAY-114 P1)
        UUID costCentre = snap.map(EmployeeSnapshot::primaryAssignment).map(x -> x.costCentreId()).orElse(null);
        LocalDate probationEnd = snap.map(EmployeeSnapshot::employment).map(x -> x.probationEndDate()).orElse(null);
        LocalDate probationPayAfterEnd = RunChecks.probationPayAfterEnd(salaries, probationEnd, start, end)
                ? probationEnd : null;
        if (probationPayAfterEnd != null) {
            notes.add("probation-pay-after-end: " + probationPayAfterEnd);
        }
        fxApplied.forEach(f -> notes.add("fx: " + f.fromCurrency() + "/VND " + f.rate().toPlainString() + " "
                + f.rateType() + " " + f.rateDate()));
        return new Assembled(in, le, resultId, resultVersion, salaryIds, notes, formulaRefs, inputIds,
                insuranceKnown, costCentre, probationPayAfterEnd, List.copyOf(fxApplied));
    }

    /** BR-PAY-013: the versions in VND (foreign-currency ones converted at the policy's rate). */
    private List<SalaryVersion> vnd(UUID le, PeriodRow period, List<SalaryVersion> versions,
            List<FxRules.Applied> applied) {
        FxService.Converted c = fx.toVnd(le, period.periodStart(), period.periodEnd(), period.payDate(), versions);
        applied.addAll(c.applied());
        return c.versions();
    }

    // ------------------------------------------------------------------------------------------ parts

    static final String TRANSFER_PREVIOUS_WAGE_DAYS = "assignment.temp_transfer.previous_wage_working_days";
    static final String TRANSFER_WAGE_FLOOR_PCT = "assignment.temp_transfer.wage_floor_pct";

    /**
     * US-PAY-053 (decision P14-06): the suspensions and temporary transfers of the period; a transfer carries the wage
     * before it and the last day paid at that wage (its first N working days of the legal entity). The protection
     * values come with People's event, else from the legal parameters People reads [verify-legal].
     */
    private List<CalcInput.Interruption> interruptions(UUID le, UUID emp, LocalDate start, LocalDate end,
            List<String> notes) {
        List<CalcInput.Interruption> out = new ArrayList<>();
        for (ProjectionStore.Interruption i : projections.interruptions(emp, start, end)) {
            if ("SUSPENSION".equals(i.kind())) {
                out.add(new CalcInput.Interruption("SUSPENSION", i.validFrom(), i.validTo(), null, null, null, false));
                continue;
            }
            LocalDate before = i.validFrom().minusDays(1);
            List<SalaryVersion> prev = projections.salaries(emp, before, before);
            if (prev.isEmpty()) {
                notes.add("temp-transfer-previous-wage-unknown");
                continue;
            }
            Integer days = i.previousWageWorkingDays() != null ? i.previousWageWorkingDays()
                    : legal(le, TRANSFER_PREVIOUS_WAGE_DAYS, i.validFrom()).map(CalcInputAssembler::decimal)
                            .map(BigDecimal::intValue).orElse(null);
            BigDecimal pct = i.wageFloorPct() != null ? i.wageFloorPct()
                    : legal(le, TRANSFER_WAGE_FLOOR_PCT, i.validFrom()).map(CalcInputAssembler::decimal).orElse(null);
            LocalDate protectedUntil = null;
            if (days != null && days > 0) {
                var wd = workingDays.between(le, i.validFrom(), i.validFrom().plusDays(days * 3L + 31));
                LocalDate d = i.validFrom().minusDays(1);
                int counted = 0;
                while (counted < days) {
                    d = d.plusDays(1);
                    if (wd.isWorkingDay(d)) {
                        counted++;
                    }
                }
                protectedUntil = d;
            }
            out.add(new CalcInput.Interruption("TEMP_TRANSFER", i.validFrom(), i.validTo(),
                    prev.getLast().baseSalaryAmount(), protectedUntil, pct, i.notBelowRegionalMinimum()));
        }
        return out;
    }

    /**
     * The PIT context (US-PAY-068..072): earlier runs of the tax month and its opening balances, the employments of
     * the person and their PIT-primary claims, and for an employment without a labour contract of the legal minimum
     * term ({@code PIT.CASUAL.MIN_CONTRACT_MONTHS}) the casual withholding with a valid 08/CK-TNCN.
     */
    private CalcInput.Pit pitContext(ProfileRow profile, Optional<EmployeeSnapshot> snap, LocalDate taxMonth,
            LocalDate taxMonthEnd, PitOptions po, List<String> notes) {
        UUID emp = profile.employmentId();
        CalcInput.Prior prior = pit.prior(emp, profile.legalEntityId(), taxMonth, po.runId(),
                po.replacesRegularOfPeriodId());
        int[] claims = pit.familyClaims(profile.personId(), taxMonth, taxMonthEnd, taxMonthEnd);
        int employments = Math.max(claims[0], 1);
        int familyClaims = claims[1];
        if (employments == 1 && familyClaims == 0) {
            familyClaims = 1; // a single employment claims the family deduction without a primary record
        }
        boolean shortContract = false;
        EmployeeDirectory.ContractSummary contract = snap.map(EmployeeSnapshot::contract).orElse(null);
        if (contract == null) {
            notes.add("contract-unknown: progressive PIT assumed");
        } else {
            Optional<Object> minMonths = legal(profile.legalEntityId(), PayrollLegalKeys.PIT_CASUAL_MIN_CONTRACT_MONTHS,
                    taxMonthEnd);
            if (minMonths.isEmpty()) {
                notes.add("legal-parameter-missing: " + PayrollLegalKeys.PIT_CASUAL_MIN_CONTRACT_MONTHS
                        + "; progressive PIT assumed");
            } else {
                shortContract = shortContract(contract, decimal(minMonths.get()).intValue());
            }
        }
        boolean commitment = shortContract && pit.employeeCommitment(emp, taxMonth.getYear());
        return new CalcInput.Pit(taxMonth, prior, shortContract, commitment, employments, familyClaims);
    }

    /**
     * No labour contract of at least {@code minMonths} (BR-PAY-054 / US-PAY-072): a service contract, a separate
     * probation contract, or a contract whose term (end inclusive) is shorter. {@code [verify-legal]}
     */
    static boolean shortContract(EmployeeDirectory.ContractSummary c, int minMonths) {
        return ContractTerms.shortContract(c.contractTypeCode(), c.startDate(), c.endDate(), minMonths);
    }

    static SalaryTerms terms(SalaryVersion v) {
        List<ContractAllowance> allowances = v.allowances().stream()
                .map(m -> new ContractAllowance(String.valueOf(m.get("component_code")), decimal(m.get("amount")),
                        Boolean.TRUE.equals(m.get("is_in_si_salary"))))
                .toList();
        return new SalaryTerms(v.validFrom(), v.validTo(), v.payBasis(), v.salaryKind(), v.baseSalaryAmount(),
                v.agreedNetAmount(), v.siSalaryAmount(), v.probationPct(), allowances);
    }

    private boolean familyDeduction(ProfileRow profile, LocalDate asOf) {
        String purposes = profile.primaryPurposesJson();
        if (purposes != null && purposes.contains("PIT_FAMILY_DEDUCTION")) {
            // a dated entry covering the period end; the projection keeps only this employment's own entries
            for (String entry : purposes.split("\\},")) {
                if (entry.contains("PIT_FAMILY_DEDUCTION")) {
                    LocalDate from = dateIn(entry, "from");
                    LocalDate to = dateIn(entry, "to");
                    if ((from == null || !from.isAfter(asOf)) && (to == null || to.isAfter(asOf))) {
                        return true;
                    }
                }
            }
            return false;
        }
        return projections.employmentsOfPerson(profile.personId()) <= 1;
    }

    private static LocalDate dateIn(String json, String field) {
        int i = json.indexOf("\"" + field + "\"");
        if (i < 0) {
            return null;
        }
        String rest = json.substring(json.indexOf(':', i) + 1).strip();
        if (rest.startsWith("null")) {
            return null;
        }
        return LocalDate.parse(rest.substring(1, 11));
    }

    private Optional<EmployeeSnapshot> snapshot(UUID emp, LocalDate asOf) {
        EmployeeDirectory d = directory.getIfAvailable();
        if (d == null) {
            return Optional.empty();
        }
        try {
            return d.snapshot(emp, asOf, java.time.Instant.now());
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private String region(UUID le, UUID location, LocalDate asOf) {
        MinWageRegions r = regions.getIfAvailable();
        if (r == null) {
            return null;
        }
        Optional<MinWageRegions.Resolution> res = location != null ? r.forLocation(location, asOf) : Optional.empty();
        if (res.isEmpty() || res.get().region() == null) {
            res = r.forLegalEntity(le, asOf);
        }
        return res.map(MinWageRegions.Resolution::region).map(Enum::name).orElse(null);
    }

    private static Map<EmployeeAttribute, Object> attributes(ProfileRow p, List<SalaryTerms> salaries,
            Optional<EmployeeSnapshot> snap, int dependants, String residency) {
        Map<EmployeeAttribute, Object> a = new HashMap<>();
        put(a, EmployeeAttribute.HIRE_DATE, p.hireDate());
        put(a, EmployeeAttribute.END_DATE, p.endDate());
        put(a, EmployeeAttribute.WORKER_CATEGORY, p.workerCategoryCode());
        put(a, EmployeeAttribute.CONTRACT_TYPE, p.contractTypeCode());
        put(a, EmployeeAttribute.TAX_RESIDENCY, residency);
        put(a, EmployeeAttribute.IS_TRADE_UNION_MEMBER, p.tradeUnionMember());
        put(a, EmployeeAttribute.DEPENDANT_COUNT, BigDecimal.valueOf(dependants));
        if (!salaries.isEmpty()) {
            SalaryTerms last = salaries.getLast();
            put(a, EmployeeAttribute.PAY_BASIS, last.payBasis());
            put(a, EmployeeAttribute.AGREED_SALARY, last.base());
        }
        snap.ifPresent(s -> {
            if (s.employment() != null) {
                put(a, EmployeeAttribute.SENIORITY_DATE, s.employment().seniorityDate());
                put(a, EmployeeAttribute.EMPLOYEE_CATEGORY, s.employment().employeeCategoryCode());
            }
            if (s.salary() != null) {
                put(a, EmployeeAttribute.PAY_SCALE_CODE, s.salary().payScaleCode());
                put(a, EmployeeAttribute.STEP_CODE, s.salary().payScaleStepCode());
            }
        });
        return a;
    }

    private static void put(Map<EmployeeAttribute, Object> m, EmployeeAttribute k, Object v) {
        if (v != null) {
            m.put(k, v);
        }
    }

    /** The structure criteria of the employee: People's snapshot when visible, else the projection. */
    private static SalaryStructureService.CriteriaView criteria(ProfileRow p, Optional<EmployeeSnapshot> snap,
            UUID payGroupId) {
        UUID grade = snap.map(EmployeeSnapshot::primaryAssignment).map(a -> a.gradeId()).orElse(null);
        String employeeCategory = snap.map(EmployeeSnapshot::employment).map(e -> e.employeeCategoryCode())
                .orElse(null);
        String contract = snap.map(EmployeeSnapshot::contract).map(c -> c.contractTypeCode())
                .orElse(p.contractTypeCode());
        return new SalaryStructureService.CriteriaView(p.legalEntityId(), grade, employeeCategory,
                p.workerCategoryCode(), contract, payGroupId);
    }

    private Map<String, ComponentDef> components(SalaryStructureService.CriteriaView criteria,
            List<SalaryTerms> salaries, LocalDate start, LocalDate end, List<String> notes,
            Map<String, RunSnapshot.FormulaRef> formulaRefs) {
        EffectivePeriod window = EffectivePeriod.ofInclusive(start, end);
        Map<UUID, ComponentRow> byId = new HashMap<>();
        for (ComponentRow c : components.components(null, "ACTIVE")) {
            byId.put(c.id(), c);
        }
        // the version in force at the period start, else the first one starting inside the period
        Map<UUID, VersionRow> version = new LinkedHashMap<>();
        for (VersionRow v : components.activeVersionsOverlapping(window)) {
            VersionRow cur = version.get(v.componentId());
            if (cur == null || !v.spec().period().validFrom().isAfter(start)) {
                version.put(v.componentId(), v);
            }
        }
        Map<UUID, LineView> lines = new HashMap<>();
        var resolved = structures.resolve(criteria, start);
        if (resolved.structure() != null) {
            resolved.structure().lines().forEach(l -> lines.put(l.componentId(), l));
        } else {
            notes.add("no-salary-structure");
        }
        Set<String> allowanceCodes = new HashSet<>();
        salaries.forEach(s -> s.allowances().forEach(a -> allowanceCodes.add(a.componentCode())));

        Map<String, ComponentDef> defs = new LinkedHashMap<>();
        var catalog = new java.util.concurrent.atomic.AtomicReference<vn.yourhrm.payroll.internal.domain.formula.PayrollCatalog>();
        Map<UUID, FormulaStore.VersionRow> formulaInForce = new HashMap<>();
        for (FormulaStore.VersionRow fv : formulas.publishedOverlapping(window)) {
            FormulaStore.VersionRow cur = formulaInForce.get(fv.formulaId());
            if (cur == null || !fv.period().validFrom().isAfter(start)) {
                formulaInForce.put(fv.formulaId(), fv);
            }
        }
        for (Map.Entry<UUID, VersionRow> e : version.entrySet()) {
            ComponentRow c = byId.get(e.getKey());
            if (c == null) {
                continue;
            }
            VersionRow v = e.getValue();
            LineView line = lines.get(c.id());
            UUID formulaId = line != null && line.formulaId() != null ? line.formulaId() : v.spec().calc().formulaId();
            CompiledFormula f = null;
            if (formulaId != null) {
                FormulaStore.VersionRow fv = formulaInForce.get(formulaId);
                if (fv == null) {
                    notes.add("formula-not-in-force: " + c.data().code());
                } else {
                    formulaRefs.put(c.data().code(), new RunSnapshot.FormulaRef(fv.id(), fv.expression(),
                            fv.languageVersion()));
                    f = compiled.get(TenantContext.current().tenantId(), fv.id(), fv.expression(),
                            fv.languageVersion(), YflType.DECIMAL, () -> {
                                if (catalog.get() == null) {
                                    catalog.set(catalogs.asOf(start));
                                }
                                return catalog.get();
                            });
                }
            }
            BigDecimal amount = line != null && line.defaultAmount() != null ? line.defaultAmount()
                    : v.spec().calc().defaultAmount();
            RoundingRule rounding = v.spec().calc().rounding() == null ? RoundingRule.DEFAULT
                    : v.spec().calc().rounding();
            CalcMethod method = f != null ? CalcMethod.FORMULA : v.spec().calc().method();
            boolean inStructure = line != null;
            defs.put(c.data().code(), new ComponentDef(c.data().code(), c.data().nameVi(), c.data().type(), method,
                    amount, f, v.spec().flags(), rounding, line != null ? line.calcOrder() : 0,
                    c.data().contractAllowance(), inStructure));
        }
        for (String code : allowanceCodes) {
            if (!defs.containsKey(code)) {
                notes.add("allowance-without-version: " + code);
            }
        }
        return defs;
    }

    private List<LocalDate> changes(CalcInput.LegalSource legal, Set<String> keys, LocalDate start, LocalDate end) {
        Set<LocalDate> out = new TreeSet<>();
        for (String key : keys) {
            Optional<Object> first = legal.value(key, start);
            if (same(first, legal.value(key, end))) {
                continue;
            }
            Optional<Object> previous = first;
            for (LocalDate d = start.plusDays(1); !d.isAfter(end); d = d.plusDays(1)) {
                Optional<Object> v = legal.value(key, d);
                if (!same(previous, v)) {
                    out.add(d);
                    previous = v;
                }
            }
        }
        return List.copyOf(out);
    }

    private static boolean same(Optional<Object> a, Optional<Object> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return a.isEmpty() && b.isEmpty();
        }
        Object x = a.get();
        Object y = b.get();
        if (x instanceof Number && y instanceof Number) {
            return new BigDecimal(x.toString()).compareTo(new BigDecimal(y.toString())) == 0;
        }
        return Objects.equals(String.valueOf(x), String.valueOf(y));
    }

    private Optional<Object> legal(UUID le, String key, LocalDate asOf) {
        LegalParameters lp = legalParameters.getIfAvailable();
        if (lp == null) {
            return Optional.empty();
        }
        return lp.value(key, new LegalParameters.Scope(le, null), asOf).map(LegalParameters.Value::value);
    }

    private boolean kpcd(UUID le, LocalDate asOf) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return true;
        }
        try {
            return s.booleanValue(CalcSettingsCatalogue.KPCD_APPLIES, new Settings.Scope(le, null), asOf);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** The tenant's deduction priority order (BR-PAY-093); null = the kernel default. */
    private List<String> deductionOrder(UUID le, LocalDate asOf) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return null;
        }
        try {
            Object v = s.value(CalcSettingsCatalogue.DEDUCTION_PRIORITY, new Settings.Scope(le, null), asOf);
            return v instanceof List<?> list && !list.isEmpty() ? list.stream().map(String::valueOf).toList() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Map<String, BigDecimal> otMultipliers(UUID le, LocalDate asOf) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return Map.of();
        }
        try {
            Object v = s.value(CalcSettingsCatalogue.OT_MULTIPLIER_PCT, new Settings.Scope(le, null), asOf);
            Map<String, BigDecimal> out = new HashMap<>();
            if (v instanceof Map<?, ?> m) {
                m.forEach((k, x) -> {
                    if (x != null) {
                        out.put(String.valueOf(k), decimal(x));
                    }
                });
            }
            return out;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    /** US-PAY-013: {@code {"mode": "HALF_UP", "unit": 1000}}; empty or invalid = no net-pay rounding. */
    private RoundingRule netPayRounding(UUID le, LocalDate asOf) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return null;
        }
        try {
            Object v = s.value(CalcSettingsCatalogue.NET_PAY_ROUNDING, new Settings.Scope(le, null), asOf);
            if (v instanceof Map<?, ?> m && m.get("unit") != null) {
                return RoundingRule.of(m.get("mode") == null ? null : String.valueOf(m.get("mode")),
                        decimal(m.get("unit")));
            }
            return null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private LookupSource lookupSource() {
        Map<String, Optional<LookupStore.PublishedVersion>> memo = new HashMap<>();
        Set<String> payScales = new HashSet<>(lookups.payScaleCodes());
        java.util.function.BiFunction<String, LocalDate, Optional<LookupStore.PublishedVersion>> inForce =
                (table, asOf) -> memo.computeIfAbsent(table + "|" + asOf, k -> lookups
                        .publishedOverlapping(List.of(table), EffectivePeriod.ofDay(asOf)).stream()
                        .filter(v -> v.version().period().contains(asOf)).findFirst());
        return new LookupSource() {
            @Override
            public Optional<Object> lookup(String table, List<String> keys, LocalDate asOf) {
                if (payScales.contains(table)) {
                    // P6-03: a pay scale is a lookup source keyed by grade code and step code
                    return keys.size() == 2 ? scales.stepAmountByGradeCode(table, keys.get(0), keys.get(1), asOf)
                            .map(a -> (Object) a) : Optional.empty();
                }
                return inForce.apply(table, asOf).flatMap(v -> v.rows().stream()
                        .filter(r -> r.keys().equals(keys)).map(LookupRow::value).filter(Objects::nonNull)
                        .findFirst());
            }

            @Override
            public List<Band> bands(String table, LocalDate asOf) {
                return inForce.apply(table, asOf).map(v -> v.rows().stream().map(LookupRow::band)
                        .filter(Objects::nonNull).sorted(java.util.Comparator.comparing(Band::from)).toList())
                        .orElse(List.of());
            }
        };
    }

    private static BigDecimal countWorking(vn.yourhrm.payroll.internal.domain.paygroup.PayCalendarPlanner.WorkingDays wd,
            LocalDate from, LocalDate to) {
        long n = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (wd.isWorkingDay(d)) {
                n++;
            }
        }
        return BigDecimal.valueOf(n);
    }

    static BigDecimal decimal(Object v) {
        return v instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(v));
    }
}
