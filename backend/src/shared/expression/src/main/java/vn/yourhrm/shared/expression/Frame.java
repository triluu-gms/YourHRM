package vn.yourhrm.shared.expression;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;

/**
 * The state of one evaluation: the host context, the limits and the step counter. Not thread-safe; one per
 * {@link CompiledFormula#evaluate} call.
 */
public final class Frame {

    /** Precision of every arithmetic operation (NFR-PAY-002): 34 significant digits, banker's rounding. */
    public static final MathContext MC = new MathContext(34, RoundingMode.HALF_EVEN);

    private final Object context;
    private final Limits limits;
    private long steps;

    Frame(Object context, Limits limits) {
        this.context = context;
        this.limits = limits;
    }

    /** The host context, which the host passed to {@link CompiledFormula#evaluate}. */
    public <T> T context(Class<T> type) {
        if (!type.isInstance(context)) {
            throw new IllegalStateException("YFL context is "
                    + (context == null ? "null" : context.getClass().getName()) + ", expected " + type.getName());
        }
        return type.cast(context);
    }

    public Limits limits() {
        return limits;
    }

    public long steps() {
        return steps;
    }

    /** Counts one node evaluation; refuses past {@link Limits#maxSteps()}. */
    public void step() {
        if (++steps > limits.maxSteps()) {
            throw Messages.calc("STEP_LIMIT", limits.maxSteps());
        }
    }

    /** {@code value} if its magnitude is inside the limit, otherwise OVERFLOW. */
    public BigDecimal checked(BigDecimal value) {
        if (value.abs().compareTo(limits.maxMagnitude()) >= 0) {
            throw Messages.calc("OVERFLOW");
        }
        return value;
    }

    /** {@code value} if it is not longer than the limit, otherwise TEXT_TOO_LONG. */
    public String checked(String value) {
        if (value.length() > limits.maxTextLength()) {
            throw Messages.calc("TEXT_TOO_LONG", limits.maxTextLength());
        }
        return value;
    }

    public static BigDecimal num(Object value) {
        return (BigDecimal) notBlank(value);
    }

    public static boolean bool(Object value) {
        return (Boolean) notBlank(value);
    }

    public static LocalDate date(Object value) {
        return (LocalDate) notBlank(value);
    }

    public static String text(Object value) {
        return (String) notBlank(value);
    }

    /** An INTEGER value as an int; OVERFLOW outside the int range. */
    public static int intValue(Object value) {
        BigDecimal v = num(value);
        try {
            return v.intValueExact();
        } catch (ArithmeticException e) {
            throw Messages.calc("OVERFLOW");
        }
    }

    public static Object notBlank(Object value) {
        if (value == null) {
            throw Messages.calc("BLANK_VALUE");
        }
        return value;
    }
}
