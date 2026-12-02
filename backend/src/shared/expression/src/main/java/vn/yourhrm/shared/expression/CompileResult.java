package vn.yourhrm.shared.expression;

import java.util.List;

/**
 * The outcome of {@link Yfl#compile}: the compiled formula when there are no errors, otherwise the diagnostics.
 * Dependencies are those found so far even when compilation failed (useful for the editor).
 */
public record CompileResult(CompiledFormula formula, YflType type, List<Dependency> dependencies,
        List<Diagnostic> errors) {

    public CompileResult {
        dependencies = List.copyOf(dependencies);
        errors = List.copyOf(errors);
    }

    public boolean ok() {
        return errors.isEmpty();
    }

    /** The compiled formula; throws when there were errors. */
    public CompiledFormula orThrow() {
        if (!ok()) {
            throw new IllegalStateException("YFL compile errors: " + errors);
        }
        return formula;
    }
}
