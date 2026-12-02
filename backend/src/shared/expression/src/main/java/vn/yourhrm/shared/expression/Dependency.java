package vn.yourhrm.shared.expression;

/**
 * A static reference of a formula: the kind its host gave it (for example {@code ELEMENT}, {@code PARAM}) and the
 * code, always a string literal in the source. Stored as {@code KIND:CODE} (US-PAY-005).
 */
public record Dependency(String kind, String code) implements Comparable<Dependency> {

    public static Dependency parse(String text) {
        int i = text.indexOf(':');
        if (i <= 0) {
            throw new IllegalArgumentException("not KIND:CODE: " + text);
        }
        return new Dependency(text.substring(0, i), text.substring(i + 1));
    }

    @Override
    public String toString() {
        return kind + ":" + code;
    }

    @Override
    public int compareTo(Dependency o) {
        int c = kind.compareTo(o.kind);
        return c != 0 ? c : code.compareTo(o.code);
    }
}
