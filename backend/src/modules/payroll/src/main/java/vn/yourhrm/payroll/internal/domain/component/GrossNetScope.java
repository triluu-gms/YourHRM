package vn.yourhrm.payroll.internal.domain.component;

/**
 * The salary agreements a component applies to (BR-PAY-002/020; DDL {@code component_version_gn_ck}): GROSS
 * agreements, NET agreements or both.
 */
public enum GrossNetScope {
    GROSS, NET, BOTH;

    public static GrossNetScope parse(String raw) {
        return Inputs.parseEnum(GrossNetScope.class, raw, "invalid-gross-net-scope", "The gross/net scope");
    }
}
