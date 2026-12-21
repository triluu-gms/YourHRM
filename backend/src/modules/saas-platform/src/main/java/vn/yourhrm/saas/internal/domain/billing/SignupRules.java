package vn.yourhrm.saas.internal.domain.billing;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks of a self-service trial sign-up (BR-SAAS-004). Pure.
 * <ul>
 *   <li>MST (mã số thuế) of an organisation: 10 digits, or 10 + "-" + 3 for a dependent unit, or 12 digits; the 10th
 *       digit is the check digit {@code 10 - (Σ dᵢ·wᵢ mod 11)} with weights 31, 29, 23, 19, 17, 13, 7, 5, 3
 *       (a result of 10 is invalid) [verify-legal: Circular 105/2020, the 12-digit personal-ID based codes from
 *       2025 are only format-checked].</li>
 *   <li>Free mail domains do not identify a company, so they never count as a duplicate company domain.</li>
 * </ul>
 */
public final class SignupRules {

    private static final Pattern FORMAT = Pattern.compile("^[0-9]{10}(-[0-9]{3})?$|^[0-9]{12}$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final int[] WEIGHTS = {31, 29, 23, 19, 17, 13, 7, 5, 3};

    public static final Set<String> FREE_DOMAINS = Set.of("gmail.com", "yahoo.com", "yahoo.com.vn", "outlook.com",
            "hotmail.com", "icloud.com", "live.com", "proton.me", "protonmail.com", "zoho.com");

    private SignupRules() {
    }

    public static boolean taxCodeFormat(String taxCode) {
        return taxCode != null && FORMAT.matcher(taxCode).matches();
    }

    /** Format and, for the 10-digit part, the check digit. */
    public static boolean validTaxCode(String taxCode) {
        if (!taxCodeFormat(taxCode)) {
            return false;
        }
        if (taxCode.length() == 12) {
            return true;
        }
        return checkDigit(taxCode.substring(0, 9)) == taxCode.charAt(9) - '0';
    }

    /** The check digit of the first nine digits, or -1 when none exists (the code cannot be valid). */
    public static int checkDigit(String nineDigits) {
        int sum = 0;
        for (int i = 0; i < 9; i++) {
            sum += (nineDigits.charAt(i) - '0') * WEIGHTS[i];
        }
        int d = 10 - (sum % 11);
        return d >= 10 ? -1 : d;
    }

    /** The 10-digit head of the MST (a dependent unit's code belongs to its parent). */
    public static String taxCodeHead(String taxCode) {
        return taxCode.length() >= 10 ? taxCode.substring(0, 10) : taxCode;
    }

    public static boolean validEmail(String email) {
        return email != null && email.length() <= 254 && EMAIL.matcher(email).matches();
    }

    public static String domain(String email) {
        return email.substring(email.indexOf('@') + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean freeDomain(String domain) {
        return FREE_DOMAINS.contains(domain);
    }

    /** A slug from the company name: ascii, lower case, dashes, 3..30 characters before the caller's suffix. */
    public static String slugBase(String companyName) {
        String ascii = Normalizer.normalize(companyName.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replaceAll("\\b(cong ty|cty|tnhh|co phan|cp|jsc|ltd|company)\\b", " ")
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (ascii.length() > 30) {
            ascii = ascii.substring(0, 30).replaceAll("-+$", "");
        }
        return ascii.length() < 3 ? "trial" : ascii;
    }
}
