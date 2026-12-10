package vn.yourhrm.saas.internal.domain.legal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class MultiContractRuleTest {

    @Test
    void everyInsuranceTypeWithAKnownRule() {
        assertThat(MultiContractRule.problem(Map.of("SI", "FIRST_CONTRACT", "HI", "HIGHEST_SALARY",
                "UI", "FIRST_CONTRACT", "OA_OD", "EACH_EMPLOYER"))).isEmpty();
        assertThat(MultiContractRule.problem(Map.of("SI", "FIRST_CONTRACT"))).isPresent();
        assertThat(MultiContractRule.problem(Map.of("SI", "X", "HI", "X", "UI", "X", "OA_OD", "X"))).isPresent();
        assertThat(MultiContractRule.problem("FIRST_CONTRACT")).isPresent();
    }
}
