package vn.yourhrm.shared.expression;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The functions a host offers: usually {@link StandardFunctions#SET} plus its own. Optionally names the function a
 * bare identifier stands for (payroll: {@code BASIC} means {@code ELEMENT("BASIC")}). Immutable.
 */
public final class FunctionSet {

    private final Map<String, FunctionDef> functions;
    private final String bareReference;

    private FunctionSet(Map<String, FunctionDef> functions, String bareReference) {
        this.functions = Collections.unmodifiableMap(new LinkedHashMap<>(functions));
        this.bareReference = bareReference;
        if (bareReference != null) {
            FunctionDef target = functions.get(bareReference);
            if (target == null || target.minArgs() != 1 || target.dependency(0) == null) {
                throw new IllegalArgumentException(
                        "bare references need a one-argument function with a dependency argument: " + bareReference);
            }
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public Optional<FunctionDef> get(String name) {
        return Optional.ofNullable(functions.get(name));
    }

    public Collection<FunctionDef> functions() {
        return functions.values();
    }

    /** The function a bare identifier is shorthand for, or null when bare identifiers are not allowed. */
    public String bareReference() {
        return bareReference;
    }

    public static final class Builder {
        private final Map<String, FunctionDef> functions = new LinkedHashMap<>();
        private String bareReference;

        public Builder add(FunctionDef def) {
            if (functions.putIfAbsent(def.name(), def) != null) {
                throw new IllegalArgumentException("duplicate function " + def.name());
            }
            return this;
        }

        public Builder addAll(FunctionSet set) {
            set.functions().forEach(this::add);
            if (set.bareReference != null && bareReference == null) {
                bareReference = set.bareReference;
            }
            return this;
        }

        public Builder bareReference(String functionName) {
            this.bareReference = functionName;
            return this;
        }

        public FunctionSet build() {
            return new FunctionSet(functions, bareReference);
        }
    }
}
