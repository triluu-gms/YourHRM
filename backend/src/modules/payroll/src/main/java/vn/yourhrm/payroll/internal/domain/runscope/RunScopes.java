package vn.yourhrm.payroll.internal.domain.runscope;

import java.util.Set;
import vn.yourhrm.payroll.internal.domain.run.PopulationFilter;
import vn.yourhrm.payroll.internal.domain.run.RunTypes;

/**
 * The scope and mode of a payroll run (BR-PAY-073, Payroll P2 Dev2), pure.
 *
 * <ul>
 * <li><b>Kind</b>: FULL (the run's whole population, the P1 behaviour), SUBSET (the employments matching a
 * {@link PopulationFilter}) or SINGLE (exactly one employment). REGULAR runs keep the filter in
 * {@code pay.run_scope.population_filter}; OFFCYCLE / BONUS / CORRECTION keep it in their own
 * {@code payroll_run.population_filter} (US-PAY-084).</li>
 * <li><b>Mode</b>: LIVE (submitted, approved and posted like any run) or SIMULATION: calculated from a sealed
 * snapshot like a live run, but never submitted ({@code pay.tg_run_scope_simulation_guard}), always PROVISIONAL,
 * writes no PIT withholding, claims no retro case, publishes no status event, so it moves no year-to-date / SI
 * balance and no bank file, GL journal or payslip can ever be made from it. Several simulations may exist next to the
 * live run of a period.</li>
 * </ul>
 * Close hold with T&amp;A (BR-PAY-082..084): a LIVE subset of a REGULAR run holds the attendance PERIOD like the full
 * run (T&amp;A has one PERIOD hold per period, so the period still has one live REGULAR run); a SIMULATION never holds
 * anything. FINAL_SETTLEMENT is already one employment; COMPARISON is already never approvable.
 */
public final class RunScopes {

    public static final String FULL = "FULL";
    public static final String SUBSET = "SUBSET";
    public static final String SINGLE = "SINGLE";
    public static final String LIVE = "LIVE";
    public static final String SIMULATION = "SIMULATION";

    public static final Set<String> KINDS = Set.of(FULL, SUBSET, SINGLE);
    public static final Set<String> MODES = Set.of(LIVE, SIMULATION);

    /** Run-level findings of the exception report. */
    public static final String SIMULATION_FINDING = "SIMULATION_RUN";
    public static final String PARTIAL_FINDING = "SCOPE_PARTIAL";

    /** The scope of a run; {@link #DEFAULT} when the run has no {@code run_scope} row. */
    public record Scope(String kind, String mode, PopulationFilter filter) {

        public Scope {
            filter = filter == null ? PopulationFilter.NONE : filter;
        }

        public boolean simulation() {
            return SIMULATION.equals(mode);
        }

        public boolean partial() {
            return !FULL.equals(kind);
        }
    }

    public static final Scope DEFAULT = new Scope(FULL, LIVE, PopulationFilter.NONE);

    private RunScopes() {
    }

    /** The run types that may be simulated (FINAL_SETTLEMENT writes back its settlement items; COMPARISON is one). */
    public static boolean simulationAllowed(String runType) {
        return RunTypes.REGULAR.equals(runType) || RunTypes.inputsOnly(runType);
    }

    /** The run types whose population may be narrowed (FINAL_SETTLEMENT is one employment already). */
    public static boolean subsetAllowed(String runType) {
        return RunTypes.REGULAR.equals(runType) || RunTypes.inputsOnly(runType);
    }

    /** The run types whose subset filter is kept in {@code run_scope} rather than on the run itself. */
    public static boolean filterInScope(String runType) {
        return RunTypes.REGULAR.equals(runType);
    }

    /** The kind a filter describes: none = FULL, exactly one employment and nothing else = SINGLE, else SUBSET. */
    public static String kindOf(PopulationFilter f) {
        if (f == null || f.isEmpty()) {
            return FULL;
        }
        boolean single = f.employmentIds().size() == 1 && f.orgUnitIds().isEmpty()
                && f.workerCategoryCodes().isEmpty() && f.employeeCategoryCodes().isEmpty();
        return single ? SINGLE : SUBSET;
    }

    /**
     * The kind asked for, checked against the filter: SINGLE needs exactly one employment, SUBSET a filter, FULL none.
     *
     * @return null when consistent, else the error code
     */
    public static String problem(String kind, PopulationFilter f) {
        String actual = kindOf(f);
        if (kind == null || kind.equals(actual)) {
            return null;
        }
        if (SINGLE.equals(kind)) {
            return "scope-single-needs-one-employment";
        }
        if (SUBSET.equals(kind) && SINGLE.equals(actual)) {
            return null;                                       // a subset of one is still a subset
        }
        return FULL.equals(kind) ? "scope-full-has-no-filter" : "scope-subset-needs-filter";
    }
}
