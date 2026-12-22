package vn.yourhrm.people.internal.application.position;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.people.api.PositionDirectory.PositionBudget;

/** Dev1 ppl-p2, BR-PPL-038 / BR-CORE-023: occupancy state and the position-control decision. */
class PositionControlRuleTest {

    static PositionBudget budget(String fte, String status, String mode) {
        return new PositionBudget(UUID.randomUUID(), "P1", "Vị trí", UUID.randomUUID(), UUID.randomUUID(),
                fte == null ? null : new BigDecimal(fte), status, mode);
    }

    @Test
    void theStateComparesTheFilledFteWithTheBudget() {
        assertThat(PositionIncumbencyService.state(null, BigDecimal.ONE)).isEqualTo("NO_BUDGET");
        assertThat(PositionIncumbencyService.state(new BigDecimal("2"), BigDecimal.ZERO)).isEqualTo("VACANT");
        assertThat(PositionIncumbencyService.state(new BigDecimal("2"), BigDecimal.ONE)).isEqualTo("PARTIALLY_FILLED");
        assertThat(PositionIncumbencyService.state(new BigDecimal("2"), new BigDecimal("2.0"))).isEqualTo("FILLED");
        assertThat(PositionIncumbencyService.state(BigDecimal.ONE, new BigDecimal("1.3"))).isEqualTo("OVER_BUDGET");
    }

    @Test
    void strictBlocksSoftWarnsAndAFreeSeatPasses() {
        var full = PositionIncumbencyService.decide(budget("1", "ACTIVE", "STRICT"), BigDecimal.ONE, BigDecimal.ONE);
        assertThat(full.decision()).isEqualTo("BLOCK");
        assertThat(full.reasons()).containsExactly("position-full");
        var soft = PositionIncumbencyService.decide(budget("1", "ACTIVE", "SOFT"), BigDecimal.ONE, new BigDecimal("0.5"));
        assertThat(soft.decision()).isEqualTo("WARN");
        var free = PositionIncumbencyService.decide(budget("2", "ACTIVE", "STRICT"), BigDecimal.ONE, BigDecimal.ONE);
        assertThat(free.decision()).isEqualTo("OK");
        var frozen = PositionIncumbencyService.decide(budget("2", "FROZEN", "STRICT"), BigDecimal.ZERO, BigDecimal.ONE);
        assertThat(frozen.reasons()).containsExactly("position-frozen");
        assertThat(frozen.decision()).isEqualTo("BLOCK");
    }
}
