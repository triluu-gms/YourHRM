package vn.yourhrm.shared.expression;

/** A place in the source: 1-based line, 1-based column, 0-based offset and length in characters. */
public record Span(int line, int column, int offset, int length) {

    public static final Span NONE = new Span(1, 1, 0, 0);
}
