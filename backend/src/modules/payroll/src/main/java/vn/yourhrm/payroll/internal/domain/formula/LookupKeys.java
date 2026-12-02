package vn.yourhrm.payroll.internal.domain.formula;

import java.math.BigDecimal;

/**
 * Canonical text of a typed lookup key, shared by {@code LOOKUP} and the stored rows of {@code pay.lookup_row}
 * (US-PAY-004): a number by value ({@code 2}, {@code 2.0} and {@code 2.00} are the same key), text as written.
 */
public final class LookupKeys {

    private LookupKeys() {
    }

    public static String canonical(Object key) {
        if (key instanceof BigDecimal d) {
            BigDecimal s = d.stripTrailingZeros();
            return (s.scale() < 0 ? s.setScale(0) : s).toPlainString();
        }
        if (key instanceof Boolean b) {
            return b ? "TRUE" : "FALSE";
        }
        return String.valueOf(key);
    }
}
