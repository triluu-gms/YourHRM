package vn.yourhrm.shared.expression;

import java.util.List;

/**
 * A formula compiled to a tree of closures (US-PAY-006). Immutable and thread-safe: cache it per formula version and
 * share it between evaluations. Each {@link #evaluate} call has its own {@link Frame} (steps, limits).
 */
public final class CompiledFormula {

    private final Eval root;
    private final YflType type;
    private final List<Dependency> dependencies;
    private final String languageVersion;
    private final Limits limits;
    private final int nodes;

    CompiledFormula(Eval root, YflType type, List<Dependency> dependencies, String languageVersion, Limits limits,
            int nodes) {
        this.root = root;
        this.type = type;
        this.dependencies = List.copyOf(dependencies);
        this.languageVersion = languageVersion;
        this.limits = limits;
        this.nodes = nodes;
    }

    /**
     * Evaluates with {@code context} as the host context (what the host's functions read through
     * {@link Frame#context}). Returns a value of {@link #type()} or null (BLANK).
     *
     * @throws EvaluationException on a calculation error; never substitutes a value
     */
    public Object evaluate(Object context) {
        return root.eval(new Frame(context, limits));
    }

    public YflType type() {
        return type;
    }

    /** Sorted, distinct. */
    public List<Dependency> dependencies() {
        return dependencies;
    }

    public String languageVersion() {
        return languageVersion;
    }

    public Limits limits() {
        return limits;
    }

    public int nodes() {
        return nodes;
    }
}
