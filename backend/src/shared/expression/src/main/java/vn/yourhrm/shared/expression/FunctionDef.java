package vn.yourhrm.shared.expression;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * One whitelisted, pure function (ADR-0008: functions come only from vendor releases, never from tenants). Built with
 * {@link #builder(String)}.
 *
 * <ul>
 * <li>A <b>signature</b> type-checks a call and gives its result type.</li>
 * <li><b>Strict</b> functions receive their argument values (BLANK refused unless {@link Builder#acceptsBlank()});
 * <b>lazy</b> ones receive the compiled arguments and evaluate what they need ({@code IF}, {@code AND}).</li>
 * <li>A <b>dependency</b> argument must be a string literal and is checked against the host's
 * {@link ReferenceCatalog} at compile time; it becomes a {@link Dependency} of the formula (US-PAY-005).</li>
 * <li>A <b>literal</b> argument must be a string literal (an option such as a rounding mode).</li>
 * </ul>
 */
public final class FunctionDef {

    /** Type-checks a call; returns the result type, or null after reporting an error on the site. */
    @FunctionalInterface
    public interface Signature {
        YflType check(CallSite site);
    }

    /** Evaluates a strict call from argument values. */
    @FunctionalInterface
    public interface StrictBody {
        Object apply(Frame frame, Object[] args);
    }

    /** Evaluates a lazy call from compiled arguments. */
    @FunctionalInterface
    public interface LazyBody {
        Object apply(Frame frame, Eval[] args);
    }

    /** The kind and its vi/en label of a dependency argument. */
    public record DependencyArg(String kind, String labelVi, String labelEn) {
    }

    /** Documentation for the catalogue and autocomplete (US-PAY-007). */
    public record Doc(String signature, String vi, String en, String example) {
    }

    private final String name;
    private final int minArgs;
    private final int maxArgs;
    private final Signature signature;
    private final StrictBody strict;
    private final LazyBody lazy;
    private final boolean acceptsBlank;
    private final Map<Integer, DependencyArg> dependencies;
    private final Set<Integer> literals;
    private final String since;
    private final Doc doc;

    private FunctionDef(Builder b) {
        this.name = b.name;
        this.minArgs = b.minArgs;
        this.maxArgs = b.maxArgs;
        this.signature = Objects.requireNonNull(b.signature, "signature of " + b.name);
        if ((b.strict == null) == (b.lazy == null)) {
            throw new IllegalStateException(b.name + ": exactly one of strict / lazy");
        }
        this.strict = b.strict;
        this.lazy = b.lazy;
        this.acceptsBlank = b.acceptsBlank;
        this.dependencies = Map.copyOf(b.dependencies);
        this.literals = Set.copyOf(b.literals);
        this.since = b.since;
        this.doc = b.doc;
    }

    public static Builder builder(String name) {
        return new Builder(name);
    }

    public String name() {
        return name;
    }

    public int minArgs() {
        return minArgs;
    }

    /** Inclusive; {@link Integer#MAX_VALUE} for variadic functions. */
    public int maxArgs() {
        return maxArgs;
    }

    public Signature signature() {
        return signature;
    }

    public StrictBody strict() {
        return strict;
    }

    public LazyBody lazy() {
        return lazy;
    }

    public boolean acceptsBlank() {
        return acceptsBlank;
    }

    public DependencyArg dependency(int index) {
        return dependencies.get(index);
    }

    /** Whether argument {@code index} must be a string literal (an option or a dependency). */
    public boolean literalOnly(int index) {
        return literals.contains(index) || dependencies.containsKey(index);
    }

    /** The YFL language version that introduced the function, for example {@code 1.0}. */
    public String since() {
        return since;
    }

    public Doc doc() {
        return doc;
    }

    /** "1", "1-3" or "1+" for messages. */
    String arityText() {
        if (minArgs == maxArgs) {
            return Integer.toString(minArgs);
        }
        return maxArgs == Integer.MAX_VALUE ? minArgs + "+" : minArgs + "-" + maxArgs;
    }

    public static final class Builder {
        private final String name;
        private int minArgs;
        private int maxArgs;
        private Signature signature;
        private StrictBody strict;
        private LazyBody lazy;
        private boolean acceptsBlank;
        private final Map<Integer, DependencyArg> dependencies = new TreeMap<>();
        private final Set<Integer> literals = new TreeSet<>();
        private String since = Yfl.LANGUAGE_VERSION;
        private Doc doc;

        private Builder(String name) {
            if (!name.matches("[A-Z][A-Z0-9_]*")) {
                throw new IllegalArgumentException("function names are upper case: " + name);
            }
            this.name = name;
        }

        public Builder args(int exactly) {
            return args(exactly, exactly);
        }

        public Builder args(int min, int max) {
            this.minArgs = min;
            this.maxArgs = max;
            return this;
        }

        public Builder varargs(int min) {
            return args(min, Integer.MAX_VALUE);
        }

        public Builder signature(Signature signature) {
            this.signature = signature;
            return this;
        }

        public Builder strict(StrictBody body) {
            this.strict = body;
            return this;
        }

        public Builder lazy(LazyBody body) {
            this.lazy = body;
            return this;
        }

        /** Strict body may receive BLANK (null) arguments. */
        public Builder acceptsBlank() {
            this.acceptsBlank = true;
            return this;
        }

        /** Argument {@code index} is a string-literal code of {@code kind}, checked against the catalog. */
        public Builder dependency(int index, String kind, String labelVi, String labelEn) {
            dependencies.put(index, new DependencyArg(kind, labelVi, labelEn));
            return this;
        }

        /** Argument {@code index} must be a string literal (an option). */
        public Builder literal(int index) {
            literals.add(index);
            return this;
        }

        public Builder since(String languageVersion) {
            this.since = languageVersion;
            return this;
        }

        public Builder doc(String signatureText, String vi, String en, String example) {
            this.doc = new Doc(signatureText, vi, en, example);
            return this;
        }

        public FunctionDef build() {
            return new FunctionDef(this);
        }
    }
}
