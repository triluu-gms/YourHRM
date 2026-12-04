package vn.yourhrm.payroll.internal.domain.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.run.PopulationFilter.Facts;

/** US-PAY-084 (decision P14-01): the chosen employees of an off-cycle run. */
class PopulationFilterTest {

    static final UUID E1 = UUID.fromString("00000000-0000-7000-8000-000000000001");
    static final UUID E2 = UUID.fromString("00000000-0000-7000-8000-000000000002");
    static final UUID ORG = UUID.fromString("00000000-0000-7000-8000-0000000000aa");

    @Test
    void noCriterionIsNoFilter() {
        PopulationFilter f = new PopulationFilter(List.of(), null, Arrays.asList(" ", null), null);
        assertThat(f.isEmpty()).isTrue();
        assertThat(f.toMap()).isNull();
        assertThat(f.matches(new Facts(E1, null, null, null))).isTrue();
        assertThat(PopulationFilter.fromMap(null)).isEqualTo(PopulationFilter.NONE);
    }

    @Test
    void everyGivenCriterionMustMatch() {
        PopulationFilter f = new PopulationFilter(List.of(E1, E2, E1), List.of(ORG), List.of(" employee "), null);
        assertThat(f.employmentIds()).containsExactly(E1, E2);
        assertThat(f.workerCategoryCodes()).containsExactly("EMPLOYEE");
        assertThat(f.matches(new Facts(E1, ORG, "employee", "X"))).isTrue();
        assertThat(f.matches(new Facts(E1, null, "EMPLOYEE", null))).isFalse();
        assertThat(f.matches(new Facts(E1, ORG, "COLLABORATOR", null))).isFalse();
        assertThat(f.matches(new Facts(UUID.randomUUID(), ORG, "EMPLOYEE", null))).isFalse();
    }

    @Test
    void theStoredFormRoundTrips() {
        PopulationFilter f = new PopulationFilter(List.of(E1), List.of(ORG), List.of(), List.of("office"));
        assertThat(PopulationFilter.fromMap(f.toMap())).isEqualTo(f);
        assertThat(f.toMap()).containsEntry("employeeCategoryCodes", List.of("OFFICE"));
    }
}
