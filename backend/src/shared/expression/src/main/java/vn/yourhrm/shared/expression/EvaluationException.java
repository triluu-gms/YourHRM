package vn.yourhrm.shared.expression;

import java.util.List;

/**
 * A calculation error at run time (division by zero, missing lookup key, missing attribute, limit). The engine never
 * substitutes a value; the host turns this into its own exception (payroll: a run exception, BR-PAY-074).
 *
 * @param code stable code, for example {@code DIV_ZERO}, {@code LOOKUP_KEY_MISSING}
 */
public final class EvaluationException extends RuntimeException {

    private final String code;
    private final List<String> args;
    private final String messageVi;
    private final String messageEn;
    private final Span span;

    public EvaluationException(String code, List<String> args, String messageVi, String messageEn, Span span) {
        super(code + ": " + messageEn, null, false, false);
        this.code = code;
        this.args = List.copyOf(args);
        this.messageVi = messageVi;
        this.messageEn = messageEn;
        this.span = span == null ? Span.NONE : span;
    }

    /** A host error with its own texts. */
    public static EvaluationException of(String code, String messageVi, String messageEn, String... args) {
        return new EvaluationException(code, List.of(args), messageVi, messageEn, null);
    }

    /** The same error placed at {@code at} (the engine adds the call site of the failing node). */
    EvaluationException at(Span at) {
        return span != Span.NONE || at == null ? this : new EvaluationException(code, args, messageVi, messageEn, at);
    }

    public String code() {
        return code;
    }

    public List<String> args() {
        return args;
    }

    public String messageVi() {
        return messageVi;
    }

    public String messageEn() {
        return messageEn;
    }

    public Span span() {
        return span;
    }
}
