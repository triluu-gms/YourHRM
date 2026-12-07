package vn.yourhrm.payroll.internal.domain.pit;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Optional;

/**
 * Personal tax code checks (BR-PAY-061, US-PAY-074). From 1/7/2025 the 12-digit CCCD number is the personal tax code;
 * older 10-digit codes (and 13-digit codes of a dependent unit, 10 + 3) stay valid with their check digit.
 * {@code [verify-legal]}: the formats and the check-digit weights below need the tax consultant's confirmation.
 * A missing or invalid code is an exception that blocks the withholding certificate (BR-PAY-059).
 */
public final class TaxCodes {

    /** Check-digit weights of the first nine digits of a 10-digit tax code. */
    private static final int[] WEIGHTS = {31, 29, 23, 19, 17, 13, 7, 5, 3};

    /** Outcome codes. */
    public static final String MISSING = "tax-code-missing";
    public static final String INVALID_FORMAT = "tax-code-invalid-format";
    public static final String INVALID_CHECK_DIGIT = "tax-code-invalid-check-digit";
    public static final String INVALID_CCCD = "tax-code-invalid-cccd";

    private TaxCodes() {
    }

    /** Digits only: NFKC, without spaces, dots and dashes. */
    public static String normalise(String code) {
        return code == null ? null : Normalizer.normalize(code, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT)
                .replaceAll("[\\s.\\-]", "");
    }

    /** The problem with {@code code}, empty when valid. */
    public static Optional<String> problem(String code) {
        String n = normalise(code);
        if (n == null || n.isEmpty()) {
            return Optional.of(MISSING);
        }
        if (!n.chars().allMatch(Character::isDigit)) {
            return Optional.of(INVALID_FORMAT);
        }
        return switch (n.length()) {
            case 10, 13 -> checkDigit(n) ? Optional.empty() : Optional.of(INVALID_CHECK_DIGIT);
            case 12 -> cccd(n) ? Optional.empty() : Optional.of(INVALID_CCCD);
            default -> Optional.of(INVALID_FORMAT);
        };
    }

    public static boolean valid(String code) {
        return problem(code).isEmpty();
    }

    /** N10 = 10 - (sum of Ni x Wi mod 11); a remainder giving 10 has no valid code. */
    static boolean checkDigit(String n) {
        int sum = 0;
        for (int i = 0; i < WEIGHTS.length; i++) {
            sum += (n.charAt(i) - '0') * WEIGHTS[i];
        }
        int check = 10 - sum % 11;
        return check < 10 && check == n.charAt(9) - '0';
    }

    /** CCCD: a province code 001..096 then the century/gender digit and the year of birth. */
    static boolean cccd(String n) {
        int province = Integer.parseInt(n.substring(0, 3));
        return province >= 1 && province <= 96;
    }
}
