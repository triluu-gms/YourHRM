package vn.yourhrm.payroll.internal.application.runscope;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.RunAccess;
import vn.yourhrm.payroll.internal.application.run.RunService;
import vn.yourhrm.payroll.internal.application.run.RunService.CreateRequest;
import vn.yourhrm.payroll.internal.application.run.RunService.PopulationRequest;
import vn.yourhrm.payroll.internal.application.run.RunService.RunView;
import vn.yourhrm.payroll.internal.domain.run.PopulationFilter;
import vn.yourhrm.payroll.internal.domain.run.RunLifecycle;
import vn.yourhrm.payroll.internal.domain.runscope.RunScopes;
import vn.yourhrm.payroll.internal.domain.runscope.RunScopes.Scope;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.payroll.internal.infra.runscope.RunScopeStore;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Runs for the whole pay group, a filtered subset or one employee, live or as a simulation (BR-PAY-073, Payroll P2
 * Dev2). The run itself is created by {@link RunService} (same validation, numbering and access as any run); this
 * service checks the scope, records it in {@code pay.run_scope} and lets a REGULAR run's subset be changed while the
 * run is not submitted. Calculation, exception report, submit and approval are the run's usual endpoints; the hooks of
 * {@link RunScopePolicy} make them honour the scope.
 */
@Service
public class RunScopeService {

    /** A scoped run to create; {@code scopeKind} null = from the population, {@code mode} null = LIVE. */
    public record ScopedCreateRequest(UUID payGroupId, UUID payPeriodId, String runType, String subtypeCode,
            String pitMonthMode, PopulationRequest population, List<String> components, String scopeKind,
            String mode, String note) {
    }

    public record ScopeView(UUID runId, String scopeKind, String mode, Map<String, Object> population, String note) {
    }

    public record ScopedRunView(RunView run, ScopeView scope) {
    }

    private final RunService runs;
    private final RunScopeStore store;
    private final RunStore runStore;
    private final RunAccess access;
    private final ProjectionStore projections;
    private final PayGroupStore groups;
    private final JsonMapper json;

    RunScopeService(RunService runs, RunScopeStore store, RunStore runStore, RunAccess access,
            ProjectionStore projections, PayGroupStore groups, JsonMapper json) {
        this.json = json;
        this.runs = runs;
        this.store = store;
        this.runStore = runStore;
        this.access = access;
        this.projections = projections;
        this.groups = groups;
    }

    @PayTransactional
    public ScopedRunView create(ScopedCreateRequest req) {
        if (req == null || req.runType() == null) {
            throw ApiException.unprocessable("run-fields-required", "The pay group, pay period and run type are"
                    + " required");
        }
        String type = req.runType().strip().toUpperCase(Locale.ROOT);
        String mode = req.mode() == null || req.mode().isBlank() ? RunScopes.LIVE
                : req.mode().strip().toUpperCase(Locale.ROOT);
        if (!RunScopes.MODES.contains(mode)) {
            throw ApiException.unprocessable("invalid-run-mode", "The run mode is LIVE or SIMULATION");
        }
        String kind = req.scopeKind() == null || req.scopeKind().isBlank() ? null
                : req.scopeKind().strip().toUpperCase(Locale.ROOT);
        if (kind != null && !RunScopes.KINDS.contains(kind)) {
            throw ApiException.unprocessable("invalid-scope-kind", "The scope is FULL, SUBSET or SINGLE");
        }
        boolean simulation = RunScopes.SIMULATION.equals(mode);
        if (simulation && !RunScopes.simulationAllowed(type)) {
            throw ApiException.unprocessable("simulation-not-allowed", "A " + type + " run cannot be simulated");
        }
        boolean narrowed = req.population() != null || kind != null && !RunScopes.FULL.equals(kind);
        if (narrowed && !RunScopes.subsetAllowed(type)) {
            throw ApiException.unprocessable("scope-not-allowed", "A " + type + " run pays its whole population");
        }
        PopulationFilter regularFilter = PopulationFilter.NONE;
        RunView created;
        if (RunScopes.filterInScope(type)) {
            UUID le = groups.group(req.payGroupId()).map(g -> g.spec().legalEntityId()).orElse(null);
            if (le != null && req.population() != null) {
                regularFilter = resolve(le, req.population());
            }
            created = runs.create(new CreateRequest(req.payGroupId(), req.payPeriodId(), type, req.subtypeCode(),
                    req.pitMonthMode(), null, null, req.components()), simulation);
        } else {
            created = runs.create(new CreateRequest(req.payGroupId(), req.payPeriodId(), type, req.subtypeCode(),
                    req.pitMonthMode(), null, req.population(), req.components()), simulation);
        }
        PopulationFilter effective = RunScopes.filterInScope(type) ? regularFilter
                : PopulationFilter.fromMap(created.population());
        String problem = RunScopes.problem(kind, effective);
        if (problem != null) {
            throw ApiException.unprocessable(problem, "The " + kind + " scope does not match the employees chosen");
        }
        String stored = kind == null ? RunScopes.kindOf(effective) : kind;
        Scope scope = new Scope(stored, mode, effective);
        store.insert(created.id(), scope, RunScopes.filterInScope(type) ? regularFilter : null, note(req.note()));
        return new ScopedRunView(created, view(created.id(), scope, note(req.note())));
    }

    /** Replaces the subset of a REGULAR run that is not submitted; a calculated run goes back to DRAFT. */
    @PayTransactional
    public ScopedRunView update(UUID runId, PopulationRequest population, String scopeKind) {
        RunRow run = access.visible(runId, PayrollPermissions.RUN_UPDATE, true);
        if (!RunScopes.filterInScope(run.runType())) {
            throw ApiException.unprocessable("scope-not-allowed", "The population of a " + run.runType()
                    + " run is changed with PUT /runs/{id}/population");
        }
        if (!RunLifecycle.CALCULABLE.contains(run.status())) {
            throw ApiException.conflict("run-not-open", "A " + run.status() + " run keeps its scope");
        }
        if ("SNAPSHOTTING".equals(run.calcPhase()) || "CALCULATING".equals(run.calcPhase())) {
            throw ApiException.conflict("calculation-running", "The run is being calculated");
        }
        PopulationFilter filter = population == null ? PopulationFilter.NONE : resolve(run.legalEntityId(), population);
        String kind = scopeKind == null || scopeKind.isBlank() ? null : scopeKind.strip().toUpperCase(Locale.ROOT);
        String problem = RunScopes.problem(kind, filter);
        if (problem != null) {
            throw ApiException.unprocessable(problem, "The " + kind + " scope does not match the employees chosen");
        }
        String stored = kind == null ? RunScopes.kindOf(filter) : kind;
        RunScopeStore.Row current = store.of(runId).orElse(null);
        if (current == null) {
            store.insert(runId, new Scope(stored, RunScopes.LIVE, filter), filter, null);
        } else {
            store.update(runId, stored, filter);
        }
        if (!RunLifecycle.DRAFT.equals(run.status())) {
            runStore.toDraft(runId);
        }
        RunScopeStore.Row after = store.of(runId).orElseThrow();
        return new ScopedRunView(runs.get(runId), view(runId, after.scope(), after.note()));
    }

    @PayTransactional(readOnly = true)
    public ScopeView get(UUID runId) {
        RunRow run = access.visible(runId, PayrollPermissions.RUN_VIEW, false);
        return store.of(runId).map(r -> view(runId, effective(run, r.scope()), r.note()))
                .orElse(view(runId, RunScopes.DEFAULT, null));
    }

    /** The scopes of the runs of a pay group / period the user may see; runs without a row are FULL / LIVE. */
    @PayTransactional(readOnly = true)
    public List<ScopeView> list(UUID payGroupId, UUID payPeriodId) {
        List<RunRow> visible = runStore.runs(null, payGroupId, payPeriodId, null, null, 500).stream()
                .filter(r -> access.can(PayrollPermissions.RUN_VIEW, r)).toList();
        Map<UUID, RunScopeStore.Row> rows = store.of(visible.stream().map(RunRow::id).toList()).stream()
                .collect(Collectors.toMap(RunScopeStore.Row::runId, Function.identity()));
        List<ScopeView> out = new ArrayList<>();
        for (RunRow r : visible) {
            RunScopeStore.Row row = rows.get(r.id());
            out.add(row == null ? view(r.id(), RunScopes.DEFAULT, null)
                    : view(r.id(), effective(r, row.scope()), row.note()));
        }
        return out;
    }

    /** The scope with the filter that applies: the run's own one for OFFCYCLE / BONUS / CORRECTION. */
    @SuppressWarnings("unchecked")
    private Scope effective(RunRow run, Scope s) {
        if (RunScopes.filterInScope(run.runType()) || run.populationFilterJson() == null) {
            return s;
        }
        return new Scope(s.kind(), s.mode(), PopulationFilter.fromMap(json.readValue(run.populationFilterJson(),
                Map.class)));
    }

    /** The REGULAR subset: listed employments of the legal entity, employee numbers resolved; unknown ones refused. */
    private PopulationFilter resolve(UUID le, PopulationRequest p) {
        List<UUID> employments = new ArrayList<>();
        if (p.employmentIds() != null) {
            for (UUID e : p.employmentIds()) {
                if (e != null && projections.profile(e).filter(x -> le.equals(x.legalEntityId())).isEmpty()) {
                    throw ApiException.unprocessable("population-employment-unknown", "Employment " + e
                            + " is not an employment of the run's legal entity");
                }
                employments.add(e);
            }
        }
        List<String> unknown = new ArrayList<>();
        if (p.employeeNos() != null) {
            for (String no : p.employeeNos()) {
                if (no != null && !no.isBlank()) {
                    projections.employmentByNumber(le, no).ifPresentOrElse(employments::add,
                            () -> unknown.add(no.strip()));
                }
            }
        }
        if (!unknown.isEmpty()) {
            throw ApiException.unprocessable("population-employee-unknown", "Unknown employee number(s): "
                    + String.join(", ", unknown), Map.of("unknownEmployeeNos", unknown));
        }
        PopulationFilter f = new PopulationFilter(employments, p.orgUnitIds(), p.workerCategoryCodes(),
                p.employeeCategoryCodes());
        if (f.isEmpty() && (p.employeeNos() != null && !p.employeeNos().isEmpty())) {
            throw ApiException.unprocessable("population-empty", "No employee chosen");
        }
        return f;
    }

    private static String note(String n) {
        return n == null || n.isBlank() ? null : n.strip();
    }

    private static ScopeView view(UUID runId, Scope s, String note) {
        return new ScopeView(runId, s.kind(), s.mode(), s.filter().toMap(), note);
    }
}
