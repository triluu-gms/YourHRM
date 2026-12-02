package vn.yourhrm.shared.expression;

/** What a {@link FunctionDef.Signature} sees of a call while type checking. */
public interface CallSite {

    String function();

    int argCount();

    YflType argType(int index);

    /** The value of a string-literal argument, or null when the argument is not a string literal. */
    String literal(int index);

    /** The catalog type of a dependency argument (see {@link FunctionDef.Builder#dependency}). */
    YflType referenceType(int index);

    /** The catalog parameters of a dependency argument ({@link ReferenceCatalog#parameters}). */
    java.util.List<YflType> referenceParameters(int index);

    /** Reports a diagnostic at argument {@code index} (or at the call when {@code index} is negative). */
    void error(int index, String code, Object... args);

    /** Reports TYP-003 unless argument {@code index} fits {@code expected}; true when it fits. */
    default boolean expect(int index, YflType expected) {
        YflType actual = argType(index);
        if (expected.accepts(actual)) {
            return true;
        }
        error(index, "YFL-TYP-003", function(), index + 1, expected, actual);
        return false;
    }

    /** Reports TYP-003 unless argument {@code index} is DECIMAL or INTEGER. */
    default boolean expectNumber(int index) {
        return expect(index, YflType.DECIMAL);
    }

    /** Checks every argument from {@code from} on is a number; true when all are. */
    default boolean expectNumbers(int from) {
        boolean ok = true;
        for (int i = from; i < argCount(); i++) {
            ok &= expectNumber(i);
        }
        return ok;
    }

    /** INTEGER when every argument from {@code from} on is INTEGER, otherwise DECIMAL. */
    default YflType numericResult(int from) {
        for (int i = from; i < argCount(); i++) {
            if (argType(i) != YflType.INTEGER) {
                return YflType.DECIMAL;
            }
        }
        return YflType.INTEGER;
    }
}
