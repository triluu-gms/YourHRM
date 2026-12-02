package vn.yourhrm.payroll.internal.domain.formula;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import vn.yourhrm.payroll.internal.domain.component.ComponentRules;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.expression.Limits;
import vn.yourhrm.shared.expression.YflType;

/** Rules of the formula header and the text of a version (BR-PAY-005). */
public final class FormulaRules {

    /** Same pattern as component and table codes. */
    static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,39}$");

    /** What {@code pay.formula.result_type} allows. */
    public static final List<YflType> RESULT_TYPES = List.of(YflType.DECIMAL, YflType.INTEGER, YflType.BOOLEAN,
            YflType.DATE, YflType.TEXT);

    private FormulaRules() {
    }

    public static String code(String raw) {
        String c = raw == null ? null : raw.strip().toUpperCase(Locale.ROOT);
        if (c == null || !CODE.matcher(c).matches()) {
            throw ApiException.unprocessable("invalid-formula-code", "The formula code is 2-40 upper-case letters,"
                    + " digits or '_', starting with a letter (e.g. CT_LUONG_THEO_CONG)");
        }
        return c;
    }

    public static String name(String raw) {
        return ComponentRules.nameVi(raw);
    }

    /** DECIMAL when empty. */
    public static YflType resultType(String raw) {
        if (raw == null || raw.isBlank()) {
            return YflType.DECIMAL;
        }
        try {
            YflType t = YflType.valueOf(raw.strip().toUpperCase(Locale.ROOT));
            if (RESULT_TYPES.contains(t)) {
                return t;
            }
        } catch (IllegalArgumentException e) {
            // fall through
        }
        throw ApiException.unprocessable("invalid-result-type",
                "The result type is DECIMAL, INTEGER, BOOLEAN, DATE or TEXT");
    }

    /** The expression as stored: required, at most the YFL source limit. Its content is checked by the compiler. */
    public static String expression(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.unprocessable("expression-required", "The formula expression is required");
        }
        if (raw.length() > Limits.DEFAULT.maxSourceLength()) {
            throw ApiException.unprocessable("expression-too-long", "A formula has at most "
                    + Limits.DEFAULT.maxSourceLength() + " characters");
        }
        return raw.strip();
    }
}
