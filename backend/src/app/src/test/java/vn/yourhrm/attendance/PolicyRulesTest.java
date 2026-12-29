package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules.InvalidRules;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules.Side;
import vn.yourhrm.attendance.internal.domain.policy.ToleranceRules;

/** Parsing of policy rules (BR-ATT-083) and the tolerance arithmetic (BR-ATT-034). */
class PolicyRulesTest {

    @Test
    void canonicalFormFillsDefaults() {
        assertThat(PolicyRules.canonical("TOLERANCE", Map.of()).toString())
                .isEqualTo("{late={graceMin=0, mode=MINUTES, deductGrace=true}, "
                        + "early={graceMin=0, mode=MINUTES, deductGrace=true}}");
        assertThat(PolicyRules.otDetection(Map.of("mode", "confirm")).mode()).isEqualTo("CONFIRM");
        var toil = PolicyRules.toil(Map.of("ratio", "1.50", "categoryRatios", Map.of("ot-rd", 2)));
        assertThat(toil.ratioOf("OT-WD")).isEqualByComparingTo("1.5");
        assertThat(toil.ratioOf("OT-RD")).isEqualByComparingTo(BigDecimal.valueOf(2));
        assertThatThrownBy(() -> PolicyRules.toil(Map.of("ratio", 0)))
                .isInstanceOf(InvalidRules.class).hasMessageContaining("ratio");
        assertThatThrownBy(() -> PolicyRules.tolerance(Map.of("late", Map.of("mode", "HALF_DAY",
                "graceMin", 10, "halfDayAfterMin", 5)))).isInstanceOf(InvalidRules.class);
    }

    @Test
    void countedMinutesFollowTheMode() {
        Side minutes = new Side(5, "MINUTES", true, null, null);
        Side excess = new Side(5, "MINUTES", false, null, null);
        Side block = new Side(0, "BLOCK", true, 15, null);
        Side half = new Side(5, "HALF_DAY", true, null, 30);
        assertThat(ToleranceRules.counted(7, minutes)).isEqualTo(7);
        assertThat(ToleranceRules.counted(7, excess)).isEqualTo(2);
        assertThat(ToleranceRules.counted(1, block)).isEqualTo(15);
        assertThat(ToleranceRules.counted(15, block)).isEqualTo(15);
        assertThat(ToleranceRules.counted(16, block)).isEqualTo(30);
        assertThat(ToleranceRules.counted(0, block)).isZero();
        assertThat(ToleranceRules.halfDay(30, half)).isFalse();
        assertThat(ToleranceRules.halfDay(31, half)).isTrue();
    }

    @Test
    void halfDayMovesHalfOfAFullDayToAbsenceOnce() {
        var t = PolicyRules.tolerance(Map.of("late", Map.of("graceMin", 5, "mode", "HALF_DAY", "halfDayAfterMin", 30)));
        var shift = new vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Shift(null, null, 5, 5, null, 0, 0,
                null, null, BigDecimal.valueOf(8), BigDecimal.ONE, null);
        var full = result(45, java.util.List.of(new vn.yourhrm.attendance.internal.domain.timesheet.DayModel.CodeQty(
                "X", BigDecimal.ONE)), BigDecimal.ONE);
        var r = ToleranceRules.apply(full, shift, t);
        assertThat(r.lateMin()).isZero();
        assertThat(r.dayValue()).isEqualByComparingTo("0.5");
        assertThat(r.codes()).extracting(c -> c.code() + "=" + c.qty().stripTrailingZeros().toPlainString())
                .containsExactlyInAnyOrder("X=0.5", "V=0.5");
        assertThat(r.exceptions()).contains(ToleranceRules.LATE_HALF_DAY).doesNotContain("LATE");
        // already half a day worked because of the shortfall: no second half day of absence
        var halfWorked = result(45, java.util.List.of(
                new vn.yourhrm.attendance.internal.domain.timesheet.DayModel.CodeQty("X", new BigDecimal("0.5")),
                new vn.yourhrm.attendance.internal.domain.timesheet.DayModel.CodeQty("V", new BigDecimal("0.5"))),
                new BigDecimal("0.5"));
        assertThat(ToleranceRules.apply(halfWorked, shift, t).dayValue()).isEqualByComparingTo("0.5");
        // below the limit: minutes, as counted
        assertThat(ToleranceRules.apply(result(20, java.util.List.of(), BigDecimal.ONE), shift, t).lateMin())
                .isEqualTo(20);
    }

    static vn.yourhrm.attendance.internal.domain.timesheet.DayModel.DayResult result(int late,
            java.util.List<vn.yourhrm.attendance.internal.domain.timesheet.DayModel.CodeQty> codes, BigDecimal value) {
        return new vn.yourhrm.attendance.internal.domain.timesheet.DayModel.DayResult("WORKDAY", "PRESENT", "X", codes,
                null, null, BigDecimal.valueOf(8), BigDecimal.valueOf(8), BigDecimal.ZERO, 0, late, 0, BigDecimal.ZERO,
                BigDecimal.ZERO, 0, value, java.util.List.of("LATE"), false, false, java.util.List.of());
    }
}
