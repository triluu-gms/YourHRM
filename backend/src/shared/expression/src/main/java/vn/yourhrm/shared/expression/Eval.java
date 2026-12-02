package vn.yourhrm.shared.expression;

/** A compiled node: evaluates to a value of its static type (see {@link YflType}), or null = BLANK. */
@FunctionalInterface
public interface Eval {

    Object eval(Frame frame);
}
