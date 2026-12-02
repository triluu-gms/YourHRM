package vn.yourhrm.payroll.internal.domain.component;

import java.util.regex.Pattern;

/**
 * Rules of the component header (BR-PAY-001): the code, the names and the status. The code is stable (People salary
 * records and formulas refer to it) and never changes after creation.
 */
public final class ComponentRules {

    /** Same pattern as DDL {@code salary_component_code_ck}. */
    static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,39}$");

    public static final int MAX_NAME = 200;

    private ComponentRules() {
    }

    /** Upper-cases and checks the code: 2-40 characters, a letter first, then letters, digits or '_'. */
    public static String code(String raw) {
        String c = Inputs.upperOrNull(raw);
        if (c == null || !CODE.matcher(c).matches()) {
            throw Inputs.invalid("invalid-component-code", "The component code is 2-40 upper-case letters, digits or"
                    + " '_', starting with a letter (e.g. LUONG_CO_BAN, PC_AN_TRUA)");
        }
        return c;
    }

    public static String nameVi(String raw) {
        String n = Inputs.textOrNull(raw);
        if (n == null) {
            throw Inputs.invalid("name-required", "The Vietnamese name is required");
        }
        return checkLength(n);
    }

    public static String nameEn(String raw) {
        String n = Inputs.textOrNull(raw);
        return n == null ? null : checkLength(n);
    }

    private static String checkLength(String n) {
        if (n.length() > MAX_NAME) {
            throw Inputs.invalid("name-too-long", "A name has at most " + MAX_NAME + " characters");
        }
        return n;
    }

    /** ACTIVE or INACTIVE; {@code null} keeps {@code current}. */
    public static String status(String raw, String current) {
        String st = raw == null ? current : Inputs.upperOrNull(raw);
        if (!"ACTIVE".equals(st) && !"INACTIVE".equals(st)) {
            throw Inputs.invalid("invalid-status", "The status is ACTIVE or INACTIVE");
        }
        return st;
    }
}
