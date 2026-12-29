package vn.yourhrm.payroll.internal.domain.runscope;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.run.PopulationFilter;

/** BR-PAY-073: scope kinds, modes and which run types may be narrowed or simulated. */
class RunScopesTest {

    static final UUID A = UUID.fromString("018f0000-0000-7000-8000-00000000000a");
    static final UUID B = UUID.fromString("018f0000-0000-7000-8000-00000000000b");
    static final UUID ORG = UUID.fromString("018f0000-0000-7000-8000-0000000000c0");

    @Test
    void theKindFollowsTheFilter() {
        assertThat(RunScopes.kindOf(PopulationFilter.NONE)).isEqualTo(RunScopes.FULL);
        assertThat(RunScopes.kindOf(new PopulationFilter(List.of(A), null, null, null))).isEqualTo(RunScopes.SINGLE);
        assertThat(RunScopes.kindOf(new PopulationFilter(List.of(A, B), null, null, null)))
                .isEqualTo(RunScopes.SUBSET);
        assertThat(RunScopes.kindOf(new PopulationFilter(List.of(A), List.of(ORG), null, null)))
                .as("one employment narrowed further is a subset").isEqualTo(RunScopes.SUBSET);
        assertThat(RunScopes.kindOf(new PopulationFilter(null, null, List.of("staff"), null)))
                .isEqualTo(RunScopes.SUBSET);
    }

    @Test
    void theKindAskedForMustMatchTheEmployeesChosen() {
        PopulationFilter one = new PopulationFilter(List.of(A), null, null, null);
        PopulationFilter two = new PopulationFilter(List.of(A, B), null, null, null);
        assertThat(RunScopes.problem(null, two)).isNull();
        assertThat(RunScopes.problem(RunScopes.SINGLE, one)).isNull();
        assertThat(RunScopes.problem(RunScopes.SINGLE, two)).isEqualTo("scope-single-needs-one-employment");
        assertThat(RunScopes.problem(RunScopes.SINGLE, PopulationFilter.NONE))
                .isEqualTo("scope-single-needs-one-employment");
        assertThat(RunScopes.problem(RunScopes.SUBSET, one)).as("a subset of one").isNull();
        assertThat(RunScopes.problem(RunScopes.SUBSET, PopulationFilter.NONE)).isEqualTo("scope-subset-needs-filter");
        assertThat(RunScopes.problem(RunScopes.FULL, two)).isEqualTo("scope-full-has-no-filter");
        assertThat(RunScopes.problem(RunScopes.FULL, PopulationFilter.NONE)).isNull();
    }

    @Test
    void finalSettlementAndComparisonAreNeitherNarrowedNorSimulated() {
        for (String type : List.of("REGULAR", "OFFCYCLE", "BONUS", "CORRECTION")) {
            assertThat(RunScopes.simulationAllowed(type)).as(type).isTrue();
            assertThat(RunScopes.subsetAllowed(type)).as(type).isTrue();
        }
        for (String type : List.of("FINAL_SETTLEMENT", "COMPARISON")) {
            assertThat(RunScopes.simulationAllowed(type)).as(type).isFalse();
            assertThat(RunScopes.subsetAllowed(type)).as(type).isFalse();
        }
        assertThat(RunScopes.filterInScope("REGULAR")).isTrue();
        assertThat(RunScopes.filterInScope("BONUS")).as("an off-cycle run keeps its own filter").isFalse();
    }

    @Test
    void theDefaultScopeIsTheP1Run() {
        assertThat(RunScopes.DEFAULT.simulation()).isFalse();
        assertThat(RunScopes.DEFAULT.partial()).isFalse();
        assertThat(new RunScopes.Scope(RunScopes.SINGLE, RunScopes.SIMULATION, null).filter())
                .isEqualTo(PopulationFilter.NONE);
    }
}
