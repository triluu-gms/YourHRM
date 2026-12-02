package vn.yourhrm.payroll.internal.application.formula;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.application.formula.FormulaGraphService.FormulaChange;
import vn.yourhrm.payroll.internal.domain.component.ApprovedRunGuard;
import vn.yourhrm.payroll.internal.domain.component.ComponentRules;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.component.RunUsage;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline.ActivationPlan;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline.Dated;
import vn.yourhrm.payroll.internal.domain.formula.FormulaRules;
import vn.yourhrm.payroll.internal.domain.formula.PayrollFunctions;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.component.ConfigUsageStore;
import vn.yourhrm.payroll.internal.infra.component.ConfigUsageStore.VersionUsage;
import vn.yourhrm.payroll.internal.infra.formula.FormulaStore;
import vn.yourhrm.payroll.internal.infra.formula.FormulaStore.FormulaRow;
import vn.yourhrm.payroll.internal.infra.formula.FormulaStore.VersionRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.expression.CompileResult;
import vn.yourhrm.shared.expression.CompiledFormula;
import vn.yourhrm.shared.expression.Dependency;
import vn.yourhrm.shared.expression.Diagnostic;
import vn.yourhrm.shared.expression.Yfl;
import vn.yourhrm.shared.expression.YflType;

/**
 * Formulas and their versions (BR-PAY-004/005, US-PAY-001..006, ADR-0008).
 *
 * <ul>
 * <li>A formula has a stable code, a name and a result type; no delete (components refer to it), only INACTIVE.
 * <li>A version is the YFL text for a date range: {@code DRAFT -> PUBLISHED -> RETIRED}. A DRAFT may be saved with
 * errors (work in progress); every save compiles it and returns the diagnostics, and stores the dependencies found.
 * <li><b>Compile on publish</b>: a version is published only if it compiles under the current language version
 * against the tenant's references as of its start date (unknown codes are refused, US-PAY-003), and if the component
 * graph of its dates stays acyclic (P9-01, 409 {@code formula-cycle} with the path). Its dependencies and language
 * version are frozen with it; the database refuses later changes to its text.
 * <li>Two PUBLISHED versions never overlap; {@code closeOpenEnded} ends the open-ended predecessor on the new start
 * date. Ending or retiring a version a submitted or approved run used is refused (409
 * {@code version-used-by-approved-run}); retiring one an ACTIVE component still uses on those dates is refused (409
 * {@code formula-in-use}).
 * </ul>
 */
@Service
public class FormulaService {

    public record FormulaInput(String code, String name, String resultType) {
    }

    public record FormulaView(UUID id, String code, String name, String resultType, String status, int version) {
    }

    public record VersionInput(LocalDate validFrom, LocalDate validTo, String expression) {
    }

    public record DiagnosticView(String code, String category, int line, int column, int length, String messageVi,
            String messageEn) {
    }

    public record RunUsageView(UUID runId, String runNo, String status, LocalDate periodFrom, LocalDate periodTo) {
    }

    /** A version, with the diagnostics of compiling it now (empty for a valid one) and the runs that used it. */
    public record VersionView(UUID id, UUID formulaId, int versionNo, LocalDate validFrom, LocalDate validTo,
            String expression, String expressionSha256, String languageVersion, List<String> dependencies,
            String status, Instant publishedAt, UUID publishedBy, int version, List<DiagnosticView> diagnostics,
            List<RunUsageView> usedBy) {
    }

    public record FormulaDetail(FormulaView formula, List<VersionView> versions) {
    }

    public record PublishResult(VersionView published, VersionView ended) {
    }

    /** The outcome of checking a text (US-PAY-007): its type, dependencies and diagnostics. */
    public record Validation(boolean ok, String type, List<String> dependencies, List<DiagnosticView> errors) {
    }

    private final FormulaStore store;
    private final ConfigUsageStore usageStore;
    private final PayrollCatalogService catalogs;
    private final FormulaGraphService graph;
    private final CompiledFormulaCache cache;

    public FormulaService(FormulaStore store, ConfigUsageStore usageStore, PayrollCatalogService catalogs,
            FormulaGraphService graph, CompiledFormulaCache cache) {
        this.store = store;
        this.usageStore = usageStore;
        this.catalogs = catalogs;
        this.graph = graph;
        this.cache = cache;
    }

    // ============================================================================================ checking

    /** Compiles {@code expression} for a formula of {@code resultType} against the references as of {@code asOf}. */
    @PayTransactional(readOnly = true)
    public Validation validate(String expression, String resultType, LocalDate asOf) {
        if (asOf == null) {
            throw ApiException.unprocessable("date-required", "The date the formula applies from (asOf) is required");
        }
        CompileResult r = compile(FormulaRules.expression(expression), FormulaRules.resultType(resultType), asOf);
        return new Validation(r.ok(), r.type() == null ? null : r.type().name(), dependencies(r), diagnostics(r));
    }

    // ============================================================================================ formulas

    @PayTransactional(readOnly = true)
    public List<FormulaView> list(String status) {
        String st = status == null || status.isBlank() ? null : ComponentRules.status(status, null);
        return store.formulas(st).stream().map(FormulaService::view).toList();
    }

    /** The formula and its versions (diagnostics of DRAFTs included). */
    @PayTransactional(readOnly = true)
    public FormulaDetail get(UUID id) {
        FormulaRow f = load(id);
        Map<UUID, List<RunUsageView>> usage = usages(id, null);
        return new FormulaDetail(view(f), store.versions(id).stream()
                .map(v -> view(f, v, usage.getOrDefault(v.id(), List.of()))).toList());
    }

    @PayTransactional
    public FormulaView create(FormulaInput in) {
        String code = FormulaRules.code(in.code());
        return view(load(store.insertFormula(code, FormulaRules.name(in.name()),
                FormulaRules.resultType(in.resultType()))));
    }

    /** Name and status; the result type only while nothing is published. The code never changes. */
    @PayTransactional
    public FormulaView update(UUID id, FormulaInput in, String status, int version) {
        FormulaRow current = lock(id);
        if (in.code() != null && !in.code().isBlank() && !FormulaRules.code(in.code()).equals(current.code())) {
            throw ApiException.conflict("formula-code-immutable", "The code of a formula never changes ("
                    + current.code() + ")");
        }
        YflType type = in.resultType() == null ? current.resultType() : FormulaRules.resultType(in.resultType());
        if (type != current.resultType() && store.versions(id).stream().anyMatch(v -> !"DRAFT".equals(v.status()))) {
            throw ApiException.conflict("formula-type-frozen", "The result type of formula " + current.code()
                    + " is fixed once a version is published; create a new formula instead");
        }
        if (!store.updateFormula(id, FormulaRules.name(in.name()), type, ComponentRules.status(status,
                current.status()), version)) {
            throw stale("formula");
        }
        return view(load(id));
    }

    // ============================================================================================ versions

    @PayTransactional(readOnly = true)
    public VersionView version(UUID formulaId, UUID versionId) {
        FormulaRow f = load(formulaId);
        return view(f, loadVersion(formulaId, versionId), usages(formulaId, versionId)
                .getOrDefault(versionId, List.of()));
    }

    /** A new DRAFT; saved even with errors, which the view lists. */
    @PayTransactional
    public VersionView createVersion(UUID formulaId, VersionInput in) {
        FormulaRow f = lock(formulaId);
        EffectivePeriod period = new EffectivePeriod(in.validFrom(), in.validTo());
        String expression = FormulaRules.expression(in.expression());
        CompileResult r = compile(expression, f.resultType(), period.validFrom());
        UUID id = store.insertVersion(formulaId, expression, Yfl.LANGUAGE_VERSION, dependencies(r), period);
        return version(formulaId, id);
    }

    @PayTransactional
    public VersionView updateVersion(UUID formulaId, UUID versionId, VersionInput in, int version) {
        FormulaRow f = lock(formulaId);
        requireDraft(loadVersion(formulaId, versionId), "changed");
        EffectivePeriod period = new EffectivePeriod(in.validFrom(), in.validTo());
        String expression = FormulaRules.expression(in.expression());
        CompileResult r = compile(expression, f.resultType(), period.validFrom());
        if (!store.updateDraft(versionId, expression, Yfl.LANGUAGE_VERSION, dependencies(r), period, version)) {
            throw stale("formula version");
        }
        return version(formulaId, versionId);
    }

    @PayTransactional
    public void deleteVersion(UUID formulaId, UUID versionId, int version) {
        lock(formulaId);
        requireDraft(loadVersion(formulaId, versionId), "deleted");
        if (!store.deleteDraft(versionId, version)) {
            throw stale("formula version");
        }
    }

    /**
     * DRAFT to PUBLISHED: compile (422 {@code formula-invalid} with the diagnostics), check the dates against the
     * other PUBLISHED versions and the runs, check the component graph (409 {@code formula-cycle}), then freeze.
     */
    @PayTransactional
    public PublishResult publish(UUID formulaId, UUID versionId, int version, boolean closeOpenEnded) {
        FormulaRow f = lock(formulaId);
        if (!"ACTIVE".equals(f.status())) {
            throw ApiException.conflict("formula-inactive", "Formula " + f.code()
                    + " is INACTIVE; reactivate it before publishing a version");
        }
        VersionRow candidate = loadVersion(formulaId, versionId);
        requireDraft(candidate, "published");
        if (candidate.version() != version) {
            throw stale("formula version");
        }
        CompileResult r = compile(candidate.expression(), f.resultType(), candidate.period().validFrom());
        if (!r.ok()) {
            throw ApiException.unprocessable("formula-invalid", "Formula " + f.code() + " version "
                    + candidate.versionNo() + " has " + r.errors().size() + " error(s); first: "
                    + r.errors().getFirst().messageEn(), Map.of("errors", diagnostics(r)));
        }
        List<VersionRow> published = published(formulaId);
        ActivationPlan plan = VersionTimeline.planActivation(dated(candidate),
                published.stream().map(FormulaService::dated).toList(), closeOpenEnded);
        if (!plan.allowed()) {
            throw new ApiException(HttpStatus.CONFLICT, "formula-version-overlap", "The dates overlap "
                    + plan.conflicts().size() + " PUBLISHED version(s) of formula " + f.code()
                    + "; retire them, or publish with closeOpenEnded to end an open-ended one",
                    Map.of("conflicts", plan.conflicts().stream().map(Dated::id).toList()));
        }
        List<String> deps = dependencies(r);
        graph.requireAcyclic(candidate.period(), new FormulaChange(formulaId, deps));
        VersionView ended = null;
        if (plan.toClose() != null) {
            VersionRow predecessor = loadVersion(formulaId, plan.toClose().id());
            LocalDate end = candidate.period().validFrom();
            requireUnchangedForRuns(f, predecessor, predecessor.period().endingOn(end), "ended on " + end);
            store.endVersion(predecessor.id(), end);
            ended = version(formulaId, predecessor.id());
        }
        if (!store.publish(versionId, Yfl.LANGUAGE_VERSION, deps, version)) {
            throw stale("formula version");
        }
        return new PublishResult(version(formulaId, versionId), ended);
    }

    /** PUBLISHED to RETIRED, unless a protected run or an ACTIVE component still uses it on its dates. */
    @PayTransactional
    public VersionView retire(UUID formulaId, UUID versionId, int version) {
        FormulaRow f = lock(formulaId);
        VersionRow current = loadVersion(formulaId, versionId);
        if (!"PUBLISHED".equals(current.status())) {
            throw ApiException.conflict("version-not-published",
                    "Only a PUBLISHED version can be retired; this one is " + current.status());
        }
        requireUnchangedForRuns(f, current, null, "retired");
        List<String> users = graph.usersOf(formulaId, current.period());
        if (!users.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "formula-in-use", "Formula " + f.code() + " version "
                    + current.versionNo() + " is used on its dates by pay component(s) " + String.join(", ", users)
                    + "; publish a replacing version, or change those components first", Map.of("components", users));
        }
        if (!store.retire(versionId, version)) {
            throw stale("formula version");
        }
        return version(formulaId, versionId);
    }

    /**
     * The compiled PUBLISHED version {@code versionId}, from the cache (US-PAY-006); for run orchestration.
     */
    @PayTransactional(readOnly = true)
    public CompiledFormula compiled(UUID formulaId, UUID versionId) {
        FormulaRow f = load(formulaId);
        VersionRow v = loadVersion(formulaId, versionId);
        if (!"PUBLISHED".equals(v.status()) && !"RETIRED".equals(v.status())) {
            throw ApiException.conflict("version-not-published", "Only a published version is compiled for runs");
        }
        return cache.get(TenantContext.current().tenantId(), v.id(), v.expression(), v.languageVersion(),
                f.resultType(), () -> catalogs.asOf(v.period().validFrom()));
    }

    // ============================================================================================ helpers

    private CompileResult compile(String expression, YflType resultType, LocalDate asOf) {
        return Yfl.compile(expression, PayrollFunctions.SET, catalogs.asOf(asOf), resultType);
    }

    private void requireUnchangedForRuns(FormulaRow f, VersionRow v, EffectivePeriod proposed, String what) {
        List<RunUsage> usages = usageStore.formulaUsages(f.id(), v.id()).stream().map(VersionUsage::usage).toList();
        List<RunUsage> broken = ApprovedRunGuard.broken(v.period(), proposed, usages);
        if (broken.isEmpty()) {
            return;
        }
        String runs = broken.stream().map(u -> u.runNo() + " (" + u.status() + ")").collect(Collectors.joining(", "));
        throw new ApiException(HttpStatus.CONFLICT, "version-used-by-approved-run", "Version " + v.versionNo()
                + " of formula " + f.code() + " cannot be " + what + ": submitted or approved payroll run(s) used it: "
                + runs + ". Publish a new version starting after the periods of those runs",
                Map.of("runs", broken.stream().map(FormulaService::usageView).toList()));
    }

    private Map<UUID, List<RunUsageView>> usages(UUID formulaId, UUID versionId) {
        return usageStore.formulaUsages(formulaId, versionId).stream().collect(Collectors.groupingBy(
                VersionUsage::versionId, Collectors.mapping(u -> usageView(u.usage()), Collectors.toList())));
    }

    private List<VersionRow> published(UUID formulaId) {
        return store.versions(formulaId).stream().filter(v -> "PUBLISHED".equals(v.status())).toList();
    }

    private static Dated dated(VersionRow v) {
        return new Dated(v.id(), v.period());
    }

    private FormulaRow load(UUID id) {
        return store.formula(id).orElseThrow(() -> ApiException.notFound("Formula", id));
    }

    private FormulaRow lock(UUID id) {
        return store.lockFormula(id).orElseThrow(() -> ApiException.notFound("Formula", id));
    }

    private VersionRow loadVersion(UUID formulaId, UUID versionId) {
        return store.version(formulaId, versionId)
                .orElseThrow(() -> ApiException.notFound("Formula version", versionId));
    }

    private static void requireDraft(VersionRow v, String what) {
        if (!"DRAFT".equals(v.status())) {
            throw ApiException.conflict("version-not-draft", "Only a DRAFT version can be " + what + "; this one is "
                    + v.status() + ". Create a new version instead");
        }
    }

    private static ApiException stale(String what) {
        return ApiException.conflict("stale-version", "The " + what + " was changed by someone else; reload it");
    }

    static List<String> dependencies(CompileResult r) {
        return r.dependencies().stream().map(Dependency::toString).toList();
    }

    static List<DiagnosticView> diagnostics(CompileResult r) {
        return r.errors().stream().map(FormulaService::view).toList();
    }

    static DiagnosticView view(Diagnostic d) {
        return new DiagnosticView(d.code(), d.category(), d.span().line(), d.span().column(), d.span().length(),
                d.messageVi(), d.messageEn());
    }

    static RunUsageView usageView(RunUsage u) {
        return new RunUsageView(u.runId(), u.runNo(), u.status(), u.period().validFrom(), u.period().validTo());
    }

    static FormulaView view(FormulaRow f) {
        return new FormulaView(f.id(), f.code(), f.name(), f.resultType().name(), f.status(), f.version());
    }

    /** A DRAFT is compiled again on every read so its diagnostics reflect today's references. */
    private VersionView view(FormulaRow f, VersionRow v, List<RunUsageView> usedBy) {
        List<DiagnosticView> diagnostics = "DRAFT".equals(v.status())
                ? diagnostics(compile(v.expression(), f.resultType(), v.period().validFrom())) : List.of();
        return new VersionView(v.id(), v.formulaId(), v.versionNo(), v.period().validFrom(), v.period().validTo(),
                v.expression(), v.expressionSha256(), v.languageVersion(), v.dependencies(), v.status(),
                v.publishedAt(), v.publishedBy(), v.version(), diagnostics, usedBy);
    }
}
