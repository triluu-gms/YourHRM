package vn.yourhrm.saas.internal.domain.legal;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * {@code insurance.multi_contract_rule} (US-SAAS-035, R3-03, BRD PR-06): per insurance type (SI = BHXH, HI = BHYT,
 * UI = BHTN, OA_OD = TNLĐ-BNN) the rule for a person with several contracts: FIRST_CONTRACT, HIGHEST_SALARY or
 * EACH_EMPLOYER. Every type must be given. [verify-legal] the defaults (SI/HI/UI FIRST_CONTRACT, OA_OD EACH_EMPLOYER;
 * HI may need HIGHEST_SALARY, decision-log §8.1).
 */
public final class MultiContractRule {

    public static final String KEY = "insurance.multi_contract_rule";
    public static final Set<String> TYPES = Set.of("SI", "HI", "UI", "OA_OD");
    public static final Set<String> RULES = Set.of("FIRST_CONTRACT", "HIGHEST_SALARY", "EACH_EMPLOYER");

    private MultiContractRule() {
    }

    /** The problem with {@code value}, or empty when it is a valid rule map. */
    public static Optional<String> problem(Object value) {
        if (!(value instanceof Map<?, ?> m)) {
            return Optional.of("an object {type: rule} is required");
        }
        if (!m.keySet().equals(TYPES)) {
            return Optional.of("give exactly the insurance types " + TYPES);
        }
        for (Object r : m.values()) {
            if (!RULES.contains(String.valueOf(r))) {
                return Optional.of("rule " + r + " is not one of " + RULES);
            }
        }
        return Optional.empty();
    }
}
