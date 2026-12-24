package vn.yourhrm.payroll.internal.application.runscope;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.run.PopulationFilter;
import vn.yourhrm.payroll.internal.domain.run.RunChecks;
import vn.yourhrm.payroll.internal.domain.run.RunChunks.Member;
import vn.yourhrm.payroll.internal.domain.runscope.RunScopes;
import vn.yourhrm.payroll.internal.domain.runscope.RunScopes.Scope;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.payroll.internal.infra.runscope.RunScopeStore;

/**
 * The hooks of the run scope (BR-PAY-073) in the shared run code ({@code RunService}, {@code RunCalculator},
 * {@code RunApprovalService}, {@code RunSupport}): every method answers "as P1" for a run without a scope row, so
 * the P1 runs and the golden packs are unchanged. Runs in the caller's transaction.
 */
@Component
public class RunScopePolicy {

    private final RunScopeStore scopes;
    private final RunStore runs;

    RunScopePolicy(RunScopeStore scopes, RunStore runs) {
        this.scopes = scopes;
        this.runs = runs;
    }

    /** The scope of the run (FULL / LIVE when none was set). */
    public Scope scope(UUID runId) {
        return scopes.of(runId).map(RunScopeStore.Row::scope).orElse(RunScopes.DEFAULT);
    }

    /** A SIMULATION run: never submitted, never posted, no status event. */
    public boolean simulation(UUID runId) {
        return scopes.simulation(runId);
    }

    /** The live runs among the given ones (a simulation never stands in the way of the live run of a period). */
    public List<RunRow> live(List<RunRow> candidates) {
        Set<UUID> sims = scopes.simulations(candidates.stream().map(RunRow::id).toList());
        return candidates.stream().filter(r -> !sims.contains(r.id())).toList();
    }

    /**
     * Narrows a REGULAR run's population to its scope filter (OFFCYCLE / BONUS / CORRECTION filter their own
     * population in the calculator already).
     */
    public void restrict(RunRow run, Map<UUID, Member> population) {
        if (!RunScopes.filterInScope(run.runType())) {
            return;
        }
        PopulationFilter filter = scope(run.id()).filter();
        if (filter.isEmpty()) {
            return;
        }
        keep(filter, population.keySet());
    }

    /** The employment ids of {@code employments} that match the run's scope (all when the run is FULL). */
    public Set<UUID> inScope(RunRow run, Collection<UUID> employments) {
        Set<UUID> out = new java.util.HashSet<>(employments);
        if (RunScopes.filterInScope(run.runType())) {
            PopulationFilter filter = scope(run.id()).filter();
            if (!filter.isEmpty()) {
                keep(filter, out);
            }
        }
        return out;
    }

    private void keep(PopulationFilter filter, Collection<UUID> employments) {
        Map<UUID, RunStore.PopulationFacts> facts = runs.populationFacts(employments);
        employments.removeIf(e -> {
            RunStore.PopulationFacts f = facts.get(e);
            return f == null || !filter.matches(new PopulationFilter.Facts(e, f.orgUnitId(), f.workerCategoryCode(),
                    f.employeeCategoryCode()));
        });
    }

    /**
     * Run-level findings of the scope for the exception report: SIMULATION_RUN (a simulation is never submitted) and
     * SCOPE_PARTIAL (a live REGULAR subset leaves {@code outside} employments of the pay group unpaid). Both WARN by
     * default, levels as configured in {@code pay.run_exception_levels}.
     */
    public List<RunChecks.Finding> findings(RunRow run, int outside, Map<String, String> levels) {
        List<RunChecks.Finding> out = new ArrayList<>();
        Scope s = scope(run.id());
        if (s.simulation()) {
            add(out, RunScopes.SIMULATION_FINDING, "A simulation: calculated to be looked at, never submitted,"
                    + " approved or posted", levels);
        } else if (s.partial() && RunScopes.filterInScope(run.runType()) && outside > 0) {
            add(out, RunScopes.PARTIAL_FINDING, outside + " employment(s) of the pay group are outside the scope of"
                    + " this run and are not paid by it", levels);
        }
        return out;
    }

    private static void add(List<RunChecks.Finding> out, String code, String message, Map<String, String> levels) {
        String level = RunChecks.level(code, RunChecks.WARN, levels);
        if (!RunChecks.OFF.equals(level)) {
            out.add(new RunChecks.Finding(code, level, message));
        }
    }
}
