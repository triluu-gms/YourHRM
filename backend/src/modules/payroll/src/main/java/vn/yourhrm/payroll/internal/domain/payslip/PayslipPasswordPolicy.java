package vn.yourhrm.payroll.internal.domain.payslip;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The rules of the payslip PDF password (US-PAY-095, BR-PAY-102, decision P15-03): at least {@link #MIN_LENGTH}
 * characters (at most {@link #MAX_LENGTH}) and not derivable from the employee's own identifiers, which anyone holding
 * the payslip or the HR file could guess: the date of birth in the usual day/month/year writings, the identity document
 * number, the personal tax code (in full or their last six digits) and the employee numbers. The comparison ignores
 * case, spaces and the separators {@code - . / _}, and a password containing such a value is refused.
 * <p>
 * The result names the broken rules only; it never contains the password nor the identifier it matched (P3).
 * Company/security policy, not a legal value [verify-legal: PDPL / Decree 13 does not prescribe a length; DPO
 * sign-off R3-04].
 */
public final class PayslipPasswordPolicy {

    public static final int MIN_LENGTH = 8;
    public static final int MAX_LENGTH = 64;
    /** Identifiers are refused in full and by their last digits when at least this long. */
    static final int TAIL_DIGITS = 6;
    /** Shorter employee numbers are too common to be refused as fragments. */
    static final int MIN_EMPLOYEE_NO = 3;

    static final List<DateTimeFormatter> BIRTH_DATE_FORMATS = List.of("ddMMyyyy", "ddMMyy", "yyyyMMdd", "yyMMdd",
            "MMddyyyy", "yyyyddMM").stream().map(DateTimeFormatter::ofPattern).toList();

    public enum Violation {
        TOO_SHORT, TOO_LONG, BLANK_CHARACTERS, BIRTH_DATE, NATIONAL_ID, TAX_CODE, EMPLOYEE_NO
    }

    /** What the password must not be derived from. */
    public record Identifiers(LocalDate birthDate, String nationalId, String taxCode, Collection<String> employeeNos) {

        public Identifiers {
            employeeNos = employeeNos == null ? List.of() : List.copyOf(employeeNos);
        }
    }

    private PayslipPasswordPolicy() {
    }

    /** The rules the password breaks; empty when acceptable. */
    public static Set<Violation> check(String password, Identifiers ids) {
        Set<Violation> out = new LinkedHashSet<>();
        if (password == null || password.isEmpty()) {
            out.add(Violation.TOO_SHORT);
            return out;
        }
        int length = password.codePointCount(0, password.length());
        if (length < MIN_LENGTH) {
            out.add(Violation.TOO_SHORT);
        }
        if (length > MAX_LENGTH) {
            out.add(Violation.TOO_LONG);
        }
        if (password.strip().length() != password.length() || password.chars().anyMatch(Character::isISOControl)) {
            out.add(Violation.BLANK_CHARACTERS);
        }
        String p = normalise(password);
        if (ids == null) {
            return out;
        }
        if (ids.birthDate() != null) {
            for (DateTimeFormatter f : BIRTH_DATE_FORMATS) {
                if (p.contains(f.format(ids.birthDate()))) {
                    out.add(Violation.BIRTH_DATE);
                    break;
                }
            }
        }
        if (derived(p, ids.nationalId())) {
            out.add(Violation.NATIONAL_ID);
        }
        if (derived(p, ids.taxCode())) {
            out.add(Violation.TAX_CODE);
        }
        for (String no : ids.employeeNos()) {
            String n = normalise(no);
            if (n.length() >= MIN_EMPLOYEE_NO && p.contains(n)) {
                out.add(Violation.EMPLOYEE_NO);
                break;
            }
        }
        return out;
    }

    /** The password contains the identifier, or its last {@link #TAIL_DIGITS} characters. */
    static boolean derived(String normalisedPassword, String identifier) {
        String id = normalise(identifier);
        if (id.isEmpty()) {
            return false;
        }
        List<String> parts = new ArrayList<>();
        parts.add(id);
        if (id.length() > TAIL_DIGITS) {
            parts.add(id.substring(id.length() - TAIL_DIGITS));
        }
        return parts.stream().anyMatch(normalisedPassword::contains);
    }

    static String normalise(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[\\s\\-./_]", "");
    }
}
