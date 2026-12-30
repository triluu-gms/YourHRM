package vn.yourhrm.people.internal.domain.appraisal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import vn.yourhrm.people.internal.domain.appraisal.AppraisalForm.Competency;
import vn.yourhrm.people.internal.domain.appraisal.AppraisalForm.RatingBand;
import vn.yourhrm.people.internal.domain.appraisal.AppraisalForm.WeightedGoal;

/** Scoring of the appraisal form (BR-PPL-090/092). */
class AppraisalFormTest {

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    static final List<RatingBand> SCALE = List.of(
            new RatingBand("A", "Xuất sắc", d("4.5"), d("10")),
            new RatingBand("B", "Tốt", d("3.5"), d("30")),
            new RatingBand("C", "Đạt", d("2.5"), d("50")),
            new RatingBand("D", "Chưa đạt", d("0"), d("10")));

    static final AppraisalForm MIXED = new AppraisalForm(d("70"), d("30"), d("5"),
            List.of(new Competency("TEAM", "Teamwork", d("50")), new Competency("OWN", "Ownership", d("50"))), SCALE);

    @Test
    void aValidFormHasNoErrors() {
        assertThat(MIXED.validate()).isEmpty();
    }

    @Test
    void configurationErrorsAreReported() {
        AppraisalForm bad = new AppraisalForm(d("60"), d("30"), d("5"),
                List.of(new Competency("X", "x", d("40"))),
                List.of(new RatingBand("A", "a", d("4"), d("60")), new RatingBand("A", "b", d("9"), null)));
        assertThat(bad.validate()).contains("weights-must-total-100", "competency-weights-must-total-100",
                "duplicate-or-blank-rating-code", "invalid-rating-min-score", "rating-scale-must-start-at-0",
                "guide-pct-must-total-100");
    }

    @Test
    void overallScoreWeighsGoalsAndCompetencies() {
        List<WeightedGoal> goals = List.of(new WeightedGoal("g1", d("60")), new WeightedGoal("g2", d("40")));
        // goals: 4*0.6 + 3*0.4 = 3.6 ; competencies: (5+3)/2 = 4 ; overall 0.7*3.6 + 0.3*4 = 3.72
        BigDecimal s = MIXED.overall(goals, Map.of("g1", d("4"), "g2", d("3")),
                Map.of("TEAM", d("5"), "OWN", d("3")));
        assertThat(s).isEqualByComparingTo("3.72");
        assertThat(MIXED.rating(s)).map(RatingBand::code).contains("B");
        assertThat(MIXED.rating(d("4.5"))).map(RatingBand::code).contains("A");
        assertThat(MIXED.rating(d("0"))).map(RatingBand::code).contains("D");
    }

    @Test
    void goalsWithoutWeightsShareEqually() {
        List<WeightedGoal> goals = List.of(new WeightedGoal("g1", null), new WeightedGoal("g2", null),
                new WeightedGoal("g3", null));
        AppraisalForm kpiOnly = new AppraisalForm(d("100"), d("0"), d("5"), List.of(), SCALE);
        assertThat(kpiOnly.overall(goals, Map.of("g1", d("5"), "g2", d("4"), "g3", d("4")), Map.of()))
                .isEqualByComparingTo("4.333");
    }

    @Test
    void missingOrOutOfRangeScoresAreRefused() {
        List<WeightedGoal> goals = List.of(new WeightedGoal("g1", d("100")));
        assertThatThrownBy(() -> MIXED.overall(goals, Map.of(), Map.of("TEAM", d("5"), "OWN", d("3"))))
                .hasMessageStartingWith("score-missing");
        assertThatThrownBy(() -> MIXED.overall(goals, Map.of("g1", d("6")), Map.of("TEAM", d("5"), "OWN", d("3"))))
                .hasMessageContaining("0..5");
        assertThatThrownBy(() -> MIXED.overall(goals, Map.of("g1", d("4"), "nope", d("1")), Map.of()))
                .hasMessageStartingWith("unknown-goal");
        assertThatThrownBy(() -> MIXED.overall(List.of(), Map.of(), Map.of()))
                .hasMessageStartingWith("goals-required");
    }

    @Test
    void distributionDeviationsBeyondTheToleranceAreReported() {
        // 10 people: 3 A (30% vs guide 10%), 3 B (30%), 4 C (40% vs 50%), 0 D (0% vs 10%)
        List<String> ratings = List.of("A", "A", "A", "B", "B", "B", "C", "C", "C", "C");
        var dev = MIXED.deviations(ratings, d("5"));
        assertThat(dev).extracting(AppraisalForm.Deviation::ratingCode).containsExactly("A", "C", "D");
        assertThat(dev.getFirst().actualPct()).isEqualByComparingTo("30");
    }

    @Test
    void cyclePhasesOnlyMoveForward() {
        assertThat(CyclePhase.GOAL_SETTING.canAdvanceTo(CyclePhase.SELF_REVIEW)).isTrue();
        assertThat(CyclePhase.MANAGER_REVIEW.canAdvanceTo(CyclePhase.SELF_REVIEW)).isFalse();
        assertThat(CyclePhase.CLOSED.canAdvanceTo(CyclePhase.CANCELLED)).isFalse();
        assertThat(CyclePhase.CALIBRATION.canAdvanceTo(CyclePhase.CANCELLED)).isTrue();
    }
}
