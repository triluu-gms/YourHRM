package vn.yourhrm.shared.expression;

import java.math.BigDecimal;

/**
 * Sandbox budgets (US-PAY-006). Tunable without a language-version change: they refuse work, they never change a
 * result.
 *
 * @param maxSourceLength characters of source text
 * @param maxNodes        AST nodes
 * @param maxDepth        nesting depth of the AST
 * @param maxSteps        node evaluations per {@link CompiledFormula#evaluate} call
 * @param maxTextLength   characters of any TEXT value
 * @param maxMagnitude    exclusive bound of the absolute value of any number
 */
public record Limits(int maxSourceLength, int maxNodes, int maxDepth, long maxSteps, int maxTextLength,
        BigDecimal maxMagnitude) {

    public static final Limits DEFAULT = new Limits(8 * 1024, 2_000, 64, 100_000, 1_000, BigDecimal.TEN.pow(24));
}
