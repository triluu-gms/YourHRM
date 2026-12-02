package vn.yourhrm.payroll.internal.domain.calc;

/**
 * A calculation that cannot produce a result (a run exception of severity ERROR, BR-PAY-074): a required legal
 * parameter is missing, a formula no longer evaluates ... The message names the cause, never an amount or PII.
 */
public class CalcError extends RuntimeException {

    private final String code;

    public CalcError(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }

    static CalcError legal(String key, String problem) {
        return new CalcError("legal-parameter-missing", "Legal parameter " + key + " " + problem);
    }
}
