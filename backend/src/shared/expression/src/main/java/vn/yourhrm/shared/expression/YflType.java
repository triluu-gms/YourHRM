package vn.yourhrm.shared.expression;

/**
 * The value types of YFL. Runtime representation: DECIMAL and INTEGER are {@link java.math.BigDecimal} (an INTEGER
 * value is always integral), BOOLEAN {@link Boolean}, DATE {@link java.time.LocalDate}, TEXT {@link String}, TABLE
 * {@link TableRef}. {@code null} is BLANK: only optional host references produce it, and only {@code ISBLANK} and the
 * lazy branches of {@code IF}/{@code CASE} may see it without a calculation error.
 */
public enum YflType {
    DECIMAL, INTEGER, BOOLEAN, DATE, TEXT, TABLE;

    public boolean numeric() {
        return this == DECIMAL || this == INTEGER;
    }

    /** INTEGER widens to DECIMAL; every other pair must be equal. Null when the two types do not mix. */
    public static YflType common(YflType a, YflType b) {
        if (a == b) {
            return a;
        }
        if (a.numeric() && b.numeric()) {
            return DECIMAL;
        }
        return null;
    }

    /** Whether a value of {@code actual} is acceptable where {@code this} is expected (INTEGER fits DECIMAL). */
    public boolean accepts(YflType actual) {
        return this == actual || (this == DECIMAL && actual == INTEGER);
    }
}
