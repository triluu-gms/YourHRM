package vn.yourhrm.payroll.internal.application.formula;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.Assembled;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.Overrides;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.PitOptions;
import vn.yourhrm.payroll.internal.application.formula.FormulaService.DiagnosticView;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ComponentDef;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.FormulaTrialContext;
import vn.yourhrm.payroll.internal.domain.calc.PayrollKernel;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.formula.FormulaDiff;
import vn.yourhrm.payroll.internal.domain.formula.FormulaRules;
import vn.yourhrm.payroll.internal.domain.formula.PayrollFunctions;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.formula.FormulaStore;
import vn.yourhrm.payroll.internal.infra.formula.FormulaStore.FormulaRow;
import vn.yourhrm.payroll.internal.infra.formula.FormulaStore.VersionRow;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.PeriodRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.shared.expression.CompileResult;
import vn.yourhrm.shared.expression.CompiledFormula;
import vn.yourhrm.shared.expression.EvaluationException;
import vn.yourhrm.shared.expression.Yfl;

/**
 * The formula IDE (BR-PAY-006, Phase 2) on top of the formula versions of BR-PAY-005:
 * <ul>
 * <li><b>Trial</b>: a formula text (a draft being written, or a saved version) evaluated for one employment and pay
 * period. The employee's input is assembled as for a simulation; the components that use the formula in the period
 * get the trial text instead of the version in force, and the kernel runs before and after. The answer has the
 * formula's value, every value it read (components, legal parameters, attendance, inputs, attributes, lookups), the
 * effect on those components and on the totals, and the kernel lines. Nothing is stored. Needs
 * {@code pay.formula.trial} on the employment's legal entity (404 outside it, as the simulation).
 * <li><b>Compare</b>: the line diff of two versions of a formula, or of a version and a text.
 * </ul>
 */
@Service
public class FormulaIdeService {

    /** @param ignoreTimesheet calculate as if attended in full (no Attendance Result), as the simulation */
    public record TrialRequest(UUID employmentId, UUID payPeriodId, String expression, UUID versionId,
            Boolean ignoreTimesheet) {
    }

    public record ReadView(String kind, String code, Object value) {
    }

    /** One component that uses the formula in the period: its amount with the version in force and with the trial. */
    public record ComponentEffect(String code, String name, BigDecimal before, BigDecimal after) {
    }

    /**
     * The trial answer. {@code segments}: the calculation segments of the employee's period (a salary change mid-period
     * splits it); {@code multiSegment} = more than one. The values read are those of one segment, while the totals are
     * the kernel's full result for the period (decision PAY-P2-09: one segment in P2, the screen says so).
     */
    public record TrialView(UUID formulaId, String formulaCode, UUID employmentId, String employeeNo,
            String fullName, UUID payPeriodId, LocalDate periodStart, LocalDate periodEnd, String expression,
            boolean ok, String type, List<DiagnosticView> errors, Object value, String evaluationError,
            List<ReadView> reads, List<ComponentEffect> components, CalcResult.Totals before,
            CalcResult.Totals after, List<CalcResult.Line> lines, List<CalcResult.Exception> exceptions,
            List<String> notes, int segments, boolean multiSegment) {
    }

    public record DiffLineView(String op, Integer oldLine, Integer newLine, String text) {
    }

    public record CompareView(UUID formulaId, UUID fromVersionId, Integer fromVersionNo, UUID toVersionId,
            Integer toVersionNo, int added, int removed, boolean identical, List<DiffLineView> lines) {
    }

    private final FormulaStore store;
    private final PayrollCatalogService catalogs;
    private final ProjectionStore projections;
    private final PayGroupStore groups;
    private final CalcInputAssembler assembler;
    private final AuthorizationService authz;

    FormulaIdeService(FormulaStore store, PayrollCatalogService catalogs, ProjectionStore projections,
            PayGroupStore groups, CalcInputAssembler assembler, AuthorizationService authz) {
        this.store = store;
        this.catalogs = catalogs;
        this.projections = projections;
        this.groups = groups;
        this.assembler = assembler;
        this.authz = authz;
    }

    // ============================================================================================ trial

    @PayTransactional(readOnly = true)
    public TrialView trial(UUID formulaId, TrialRequest req) {
        if (req == null || req.employmentId() == null || req.payPeriodId() == null) {
            throw ApiException.unprocessable("employment-and-period-required", "The employment and the pay period"
                    + " are required");
        }
        FormulaRow f = store.formula(formulaId).orElseThrow(() -> ApiException.notFound("Formula", formulaId));
        String text;
        if (req.expression() != null && !req.expression().isBlank()) {
            text = FormulaRules.expression(req.expression());
        } else if (req.versionId() != null) {
            text = store.version(formulaId, req.versionId())
                    .orElseThrow(() -> ApiException.notFound("Formula version", req.versionId())).expression();
        } else {
            throw ApiException.unprocessable("expression-or-version-required", "Give the formula text or a version"
                    + " to try");
        }
        ProfileRow profile = projections.profile(req.employmentId())
                .filter(p -> authz.can(PayrollPermissions.FORMULA_TRIAL,
                        new AuthorizationTarget.LegalEntity(p.legalEntityId())))
                .orElseThrow(() -> ApiException.notFound("employment", req.employmentId()));
        PeriodRow period = groups.period(req.payPeriodId())
                .orElseThrow(() -> ApiException.notFound("pay period", req.payPeriodId()));

        CompileResult compiled = Yfl.compile(text, PayrollFunctions.SET, catalogs.asOf(period.periodStart()),
                f.resultType());
        List<DiagnosticView> errors = FormulaService.diagnostics(compiled);
        if (!compiled.ok()) {
            return new TrialView(f.id(), f.code(), profile.employmentId(), profile.employeeNo(), profile.fullName(),
                    period.id(), period.periodStart(), period.periodEnd(), text, false, null, errors, null, null,
                    List.of(), List.of(), null, null, List.of(), List.of(), List.of(), 0, false);
        }
        CompiledFormula formula = compiled.formula();

        Assembled a = assembler.assemble(profile, period, new Overrides(null, null, null, Boolean.TRUE.equals(req.ignoreTimesheet())),
                PitOptions.simulationReplacing(period.id()));
        Set<String> users = usersOf(f.id(), a, period);
        CalcInput base = a.input();
        CalcResult before = calculate(base);
        CalcInput trialInput = users.isEmpty() ? base : withFormula(base, users, formula);
        CalcResult after = users.isEmpty() ? before : calculate(trialInput);

        FormulaTrialContext ctx = new FormulaTrialContext(trialInput, after);
        Object value = null;
        String evaluationError = null;
        try {
            value = formula.evaluate(ctx);
        } catch (EvaluationException e) {
            evaluationError = e.getMessage();
        } catch (CalcError e) {
            evaluationError = e.code() + ": " + e.getMessage();
        }
        Map<String, BigDecimal> was = totals(before);
        Map<String, BigDecimal> now = totals(after);
        List<ComponentEffect> effects = users.stream().map(code -> new ComponentEffect(code,
                base.components().get(code).name(), was.getOrDefault(code, BigDecimal.ZERO),
                now.getOrDefault(code, BigDecimal.ZERO))).toList();
        return new TrialView(f.id(), f.code(), profile.employmentId(), profile.employeeNo(), profile.fullName(),
                period.id(), period.periodStart(), period.periodEnd(), text, true, compiled.type().name(), errors,
                value, evaluationError,
                ctx.reads().stream().map(r -> new ReadView(r.kind(), r.code(), r.value())).toList(), effects,
                before.totals(), after.totals(), after.lines(), after.exceptions(), a.notes(), segments(after),
                segments(after) > 1);
    }

    /** The kernel's calculation segments of the period (at least one). */
    static int segments(CalcResult r) {
        return r.segments() == null ? 1 : Math.max(1, r.segments().size());
    }

    /** The components of the employee's input whose formula (component version or structure line) is {@code formulaId}. */
    private Set<String> usersOf(UUID formulaId, Assembled a, PeriodRow period) {
        Set<UUID> versionIds = new java.util.HashSet<>();
        store.versions(formulaId).forEach(v -> versionIds.add(v.id()));
        Set<String> codes = new LinkedHashSet<>();
        a.formulas().forEach((code, ref) -> {
            if (versionIds.contains(ref.versionId())) {
                codes.add(code);
            }
        });
        // a formula not yet in force (only drafts): the components that point at it
        EffectivePeriod window = new EffectivePeriod(period.periodStart(), period.periodEnd().plusDays(1));
        store.formulaUses(window).stream().filter(u -> formulaId.equals(u.formulaId()))
                .filter(u -> !a.formulas().containsKey(u.componentCode()))
                .filter(u -> a.input().components().containsKey(u.componentCode()))
                .forEach(u -> codes.add(u.componentCode()));
        return codes;
    }

    private static CalcInput withFormula(CalcInput in, Set<String> codes, CompiledFormula formula) {
        Map<String, ComponentDef> defs = new LinkedHashMap<>(in.components());
        for (String code : codes) {
            ComponentDef d = defs.get(code);
            defs.put(code, new ComponentDef(d.code(), d.name(), d.type(), CalcMethod.FORMULA, d.defaultAmount(),
                    formula, d.flags(), d.rounding(), d.calcOrder(), d.contractAllowance(), d.inStructure()));
        }
        return new CalcInput(in.period(), in.employee(), in.salaries(), in.attendance(), in.inputs(), defs,
                in.legal(), in.lookups(), in.settings(), in.pit(), in.deductions(), in.adjustments(),
                in.interruptions());
    }

    private static Map<String, BigDecimal> totals(CalcResult r) {
        Map<String, BigDecimal> m = new HashMap<>();
        r.lines().forEach(l -> {
            if (l.amount() != null) {
                m.merge(l.code(), l.amount(), BigDecimal::add);
            }
        });
        return m;
    }

    private static CalcResult calculate(CalcInput in) {
        try {
            return PayrollKernel.calculate(in);
        } catch (CalcError e) {
            throw ApiException.unprocessable(e.code(), e.getMessage());
        }
    }

    // ============================================================================================ compare

    /**
     * The diff from version {@code fromVersionId} to version {@code toVersionId} or, when {@code toText} is given, to
     * that text (the draft in the editor).
     */
    @PayTransactional(readOnly = true)
    public CompareView compare(UUID formulaId, UUID fromVersionId, UUID toVersionId, String toText) {
        store.formula(formulaId).orElseThrow(() -> ApiException.notFound("Formula", formulaId));
        if (fromVersionId == null || toVersionId == null && toText == null) {
            throw ApiException.unprocessable("versions-required", "Give the version to compare from and the version"
                    + " or text to compare to");
        }
        VersionRow from = loadVersion(formulaId, fromVersionId);
        VersionRow to = toVersionId == null ? null : loadVersion(formulaId, toVersionId);
        FormulaDiff.Result r = FormulaDiff.diff(from.expression(), to == null ? toText : to.expression());
        return new CompareView(formulaId, from.id(), from.versionNo(), to == null ? null : to.id(),
                to == null ? null : to.versionNo(), r.added(), r.removed(), r.identical(), r.lines().stream()
                        .map(l -> new DiffLineView(l.op().name(), l.oldLine(), l.newLine(), l.text())).toList());
    }

    private VersionRow loadVersion(UUID formulaId, UUID versionId) {
        return store.version(formulaId, versionId)
                .orElseThrow(() -> ApiException.notFound("Formula version", versionId));
    }
}
