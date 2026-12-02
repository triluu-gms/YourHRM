package vn.yourhrm.shared.expression;

/**
 * Entry point of the YourHRM Formula Language (ADR-0008).
 *
 * <pre>
 * CompileResult r = Yfl.compile("ROUND(BASIC * 0.105, 0, \"HALF_UP\")", payrollFunctions, catalog, YflType.DECIMAL);
 * if (r.ok()) { Object value = r.formula().evaluate(payrollContext); }
 * </pre>
 *
 * Within one language version the semantics of every function are frozen (approved runs replay for 10 years); a new
 * function is a minor bump ({@link FunctionDef.Builder#since}), a behaviour change a new function or a major version.
 */
public final class Yfl {

    /** The current language version, stored on every formula version ({@code pay.formula_version.language_version}). */
    public static final String LANGUAGE_VERSION = "1.0";

    private Yfl() {
    }

    /** Compiles with the current language version and {@link Limits#DEFAULT}. */
    public static CompileResult compile(String source, FunctionSet functions, ReferenceCatalog catalog,
            YflType expected) {
        return compile(source, functions, catalog, expected, LANGUAGE_VERSION, Limits.DEFAULT);
    }

    /**
     * @param expected        the type the formula must return (INTEGER is accepted where DECIMAL is expected), or
     *                        null for any
     * @param languageVersion the version the formula was written for; functions introduced later are refused
     */
    public static CompileResult compile(String source, FunctionSet functions, ReferenceCatalog catalog,
            YflType expected, String languageVersion, Limits limits) {
        return Compiler.compile(source, functions, catalog == null ? ReferenceCatalog.EMPTY : catalog, expected,
                languageVersion, limits);
    }
}
