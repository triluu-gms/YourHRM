package vn.yourhrm.people.internal.domain.gradeprogression;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.people.internal.domain.gradeprogression.GradeStep.Version;

class GradeStepTest {

    static final UUID G1 = UUID.randomUUID();
    static final UUID G2 = UUID.randomUUID();
    static final LocalDate D2022 = LocalDate.of(2022, 3, 1);
    static final LocalDate D2023 = LocalDate.of(2023, 7, 1);
    static final LocalDate D2024 = LocalDate.of(2024, 1, 15);

    @Test
    void theGradeIsHeldFromTheFirstOfContiguousVersionsWithThatGrade() {
        // a transfer in 2024 does not restart the grade clock
        List<Version> v = List.of(new Version(D2022, D2023, G2), new Version(D2023, D2024, G1),
                new Version(D2024, null, G1));
        assertThat(GradeStep.gradeStart(v, LocalDate.of(2025, 1, 1))).isEqualTo(D2023);
        assertThat(GradeStep.gradeStart(v, LocalDate.of(2022, 6, 1))).isEqualTo(D2022);
    }

    @Test
    void aGapOrAnotherGradeRestartsTheClockAndNoGradeHasNoStart() {
        List<Version> gap = List.of(new Version(D2022, D2023.minusDays(10), G1), new Version(D2023, null, G1));
        assertThat(GradeStep.gradeStart(gap, D2024)).isEqualTo(D2023);
        assertThat(GradeStep.gradeStart(List.of(new Version(D2022, null, null)), D2024)).isNull();
        assertThat(GradeStep.gradeStart(List.of(new Version(D2024, null, G1)), D2023)).isNull();
    }

    @Test
    void eligibilityIsTheIntervalPlusExtensionsAfterTheGradeStart() {
        assertThat(GradeStep.eligibleOn(D2023, 36, 0)).isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(GradeStep.eligibleOn(D2023, 36, 6)).isEqualTo(LocalDate.of(2027, 1, 1));
    }
}
