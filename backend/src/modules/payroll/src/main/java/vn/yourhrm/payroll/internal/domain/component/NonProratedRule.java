package vn.yourhrm.payroll.internal.domain.component;

/**
 * How a component that is not prorated behaves for a part-period employee (BR-PAY-022; DDL
 * {@code component_version_nonprorated_ck}): paid in full, not paid, or paid in full only from a threshold of paid
 * days (e.g. in full when at least 15 days).
 */
public enum NonProratedRule {
    FULL, NONE, THRESHOLD;

    public static NonProratedRule parse(String raw) {
        return Inputs.parseEnum(NonProratedRule.class, raw, "invalid-non-prorated-rule", "The non-prorated rule");
    }
}
