package vn.yourhrm.payroll.internal.domain.formula;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** US-PAY-005: dependencies form a DAG; cycles are found with their path; the evaluation order is deterministic. */
class ComponentGraphTest {

    @Test
    void anAcyclicGraphHasNoCycleAndADependencyFirstOrder() {
        ComponentGraph g = new ComponentGraph()
                .addEdge("GROSS", "BASIC").addEdge("GROSS", "OT_PAY").addEdge("OT_PAY", "HOURLY_RATE")
                .addEdge("HOURLY_RATE", "BASIC").addEdge("NET", "GROSS").addEdge("NET", "SI_EE")
                .addEdge("SI_EE", "BASIC");
        assertThat(g.findCycle()).isEmpty();
        assertThat(g.order(Set.of("NET", "GROSS", "OT_PAY", "HOURLY_RATE", "BASIC", "SI_EE"), Map.of()))
                .containsExactly("BASIC", "HOURLY_RATE", "OT_PAY", "GROSS", "SI_EE", "NET");
        assertThat(g.transitiveDependenciesOf("NET")).containsExactly("BASIC", "GROSS", "HOURLY_RATE", "OT_PAY",
                "SI_EE");
        assertThat(g.dependentsOf("BASIC")).containsExactly("GROSS", "HOURLY_RATE", "NET", "OT_PAY", "SI_EE");
    }

    @Test
    void calcOrderBreaksTiesThenCode() {
        ComponentGraph g = new ComponentGraph().addNode("A").addNode("B").addNode("C").addEdge("C", "A");
        assertThat(g.order(Set.of("A", "B", "C"), Map.of())).containsExactly("A", "B", "C");
        assertThat(g.order(Set.of("A", "B", "C"), Map.of("B", -1))).containsExactly("B", "A", "C");
        assertThat(g.order(Set.of("A", "B", "C"), Map.of("A", 5, "B", 1, "C", 0))).containsExactly("B", "A", "C");
    }

    @Test
    void dependenciesOutsideTheStructureAreIgnoredInTheOrder() {
        ComponentGraph g = new ComponentGraph().addEdge("GROSS", "BONUS").addEdge("GROSS", "BASIC");
        assertThat(g.order(Set.of("GROSS", "BASIC"), Map.of())).containsExactly("BASIC", "GROSS");
    }

    @Test
    void cyclesAreFoundWithTheirPath() {
        assertThat(new ComponentGraph().addEdge("BASIC", "BASIC").findCycle()).hasValue(
                java.util.List.of("BASIC", "BASIC"));
        assertThat(new ComponentGraph().addEdge("A", "B").addEdge("B", "A").findCycle())
                .hasValue(java.util.List.of("A", "B", "A"));
        ComponentGraph threeHops = new ComponentGraph().addEdge("GROSS", "OT_PAY").addEdge("OT_PAY", "HOURLY_RATE")
                .addEdge("HOURLY_RATE", "GROSS").addEdge("NET", "GROSS");
        assertThat(threeHops.findCycle()).hasValue(java.util.List.of("GROSS", "OT_PAY", "HOURLY_RATE", "GROSS"));
        assertThatThrownBy(() -> threeHops.order(Set.of("GROSS", "OT_PAY", "HOURLY_RATE"), Map.of()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void replacingAComponentsEdgesCanBreakACycle() {
        ComponentGraph g = new ComponentGraph().addEdge("A", "B").addEdge("B", "A");
        g.clearEdges("B").addEdge("B", "C");
        assertThat(g.findCycle()).isEmpty();
    }

    @Test
    void aLongChainIsCheckedWithoutRecursion() {
        ComponentGraph g = new ComponentGraph();
        for (int i = 0; i < 20_000; i++) {
            g.addEdge("C" + i, "C" + (i + 1));
        }
        assertThat(g.findCycle()).isEmpty();
        g.addEdge("C20000", "C0");
        assertThat(g.findCycle()).isPresent().get().satisfies(p -> assertThat(p).hasSize(20_002));
    }
}
