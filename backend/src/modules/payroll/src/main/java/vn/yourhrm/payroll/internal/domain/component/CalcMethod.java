package vn.yourhrm.payroll.internal.domain.component;

/** How the amount of a component is obtained (BR-PAY-001; DDL {@code component_version_method_ck}). */
public enum CalcMethod {
    /** A fixed default amount on the version (overridable per employee by later stories). */
    FIXED,
    /** A YFL formula ({@code pay.formula}, ADR-0008); the version references the formula, resolved by date. */
    FORMULA,
    /** Entered by hand as a variable input. */
    MANUAL,
    /** Imported as a variable input (Core import engine). */
    IMPORT,
    /** A quantity taken from the T&amp;A Attendance Result. */
    ATTENDANCE;

    public static CalcMethod parse(String raw) {
        return Inputs.parseEnum(CalcMethod.class, raw, "invalid-calc-method", "The calculation method");
    }
}
