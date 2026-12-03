package vn.yourhrm.payroll.internal.domain.golden;

/** A golden file that does not follow the format (US-PAY-115): the pack does not load, nothing runs. */
public class GoldenFormatException extends RuntimeException {

    public GoldenFormatException(String message) {
        super(message);
    }
}
