package vn.yourhrm.people.internal.application.position;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** Dev1 ppl-p2, BR-PPL-038 / BR-CORE-023: occupancy state (the control decision is Core's, CORE-P2-38). */
class PositionControlRuleTest {

    @Test
    void theStateComparesTheFilledFteWithTheBudget() {
        assertThat(PositionIncumbencyService.state(null, BigDecimal.ONE)).isEqualTo("NO_BUDGET");
        assertThat(PositionIncumbencyService.state(new BigDecimal("2"), BigDecimal.ZERO)).isEqualTo("VACANT");
        assertThat(PositionIncumbencyService.state(new BigDecimal("2"), BigDecimal.ONE)).isEqualTo("PARTIALLY_FILLED");
        assertThat(PositionIncumbencyService.state(new BigDecimal("2"), new BigDecimal("2.0"))).isEqualTo("FILLED");
        assertThat(PositionIncumbencyService.state(BigDecimal.ONE, new BigDecimal("1.3"))).isEqualTo("OVER_BUDGET");
    }
}
