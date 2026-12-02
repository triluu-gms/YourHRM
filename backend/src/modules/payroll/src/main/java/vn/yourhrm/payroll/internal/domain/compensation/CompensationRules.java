package vn.yourhrm.payroll.internal.domain.compensation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Rules of the compensation catalogue Payroll owns and keeps always on (R2-18, IF-PAY-P-02, US-PAY-015): pay scales
 * (thang bảng lương) with their effective-dated steps (grade × step, an amount or a coefficient of a base), and grade
 * bands (min-mid-max per Core grade). Amounts are VND {@code numeric(19,4)}, never floating point.
 */
public final class CompensationRules {

    static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_.-]{1,39}$");
    static final Pattern STEP = Pattern.compile("^[A-Z0-9][A-Z0-9_.-]{0,19}$");
    static final Pattern PARAM_KEY = Pattern.compile("^[A-Za-z][A-Za-z0-9_.]{1,99}$");
    public static final int MAX_NAME = 200;

    private CompensationRules() {
    }

    public enum ScaleType { AMOUNT, COEFFICIENT }

    /** A pay scale header as checked. */
    public record ScaleSpec(String code, String name, UUID legalEntityId, ScaleType type, String baseParamKey,
            BigDecimal baseAmount, String registeredRef) {
    }

    /** A step as checked; {@code validTo} exclusive. */
    public record StepSpec(UUID gradeId, String stepCode, int stepNo, BigDecimal amount, BigDecimal coefficient,
            Integer monthsToNextStep, LocalDate validFrom, LocalDate validTo) {
    }

    /** A grade band as checked; {@code validTo} exclusive. */
    public record BandSpec(UUID gradeId, UUID legalEntityId, BigDecimal min, BigDecimal mid, BigDecimal max,
            LocalDate validFrom, LocalDate validTo) {
    }

    public static ScaleSpec scale(String code, String name, UUID legalEntityId, String type, String baseParamKey,
            BigDecimal baseAmount, String registeredRef) {
        String c = upper(code);
        if (c == null || !CODE.matcher(c).matches()) {
            throw invalid("invalid-pay-scale-code", "The pay scale code is 2-40 upper-case letters, digits, '_', '.' or"
                    + " '-', starting with a letter");
        }
        String n = name == null || name.isBlank() ? null : name.strip();
        if (n == null || n.length() > MAX_NAME) {
            throw invalid("invalid-name", "The name is required, at most " + MAX_NAME + " characters");
        }
        ScaleType t = type == null ? ScaleType.AMOUNT : parse(type);
        String key = baseParamKey == null || baseParamKey.isBlank() ? null : baseParamKey.strip();
        if (t == ScaleType.AMOUNT && (key != null || baseAmount != null)) {
            throw invalid("base-not-allowed", "An AMOUNT scale has no base; its steps carry the amounts");
        }
        if (t == ScaleType.COEFFICIENT) {
            if ((key == null) == (baseAmount == null)) {
                throw invalid("base-required", "A COEFFICIENT scale multiplies either a legal parameter"
                        + " (baseParamKey, e.g. the reference level) or a company base amount, exactly one");
            }
            if (key != null && !PARAM_KEY.matcher(key).matches()) {
                throw invalid("invalid-param-key", "The base parameter key is a Legal Parameter Service key");
            }
            if (baseAmount != null) {
                money(baseAmount, "baseAmount");
            }
        }
        String ref = registeredRef == null || registeredRef.isBlank() ? null : registeredRef.strip();
        return new ScaleSpec(c, n, legalEntityId, t, key, baseAmount, ref);
    }

    public static StepSpec step(ScaleType type, UUID gradeId, String stepCode, Integer stepNo, BigDecimal amount,
            BigDecimal coefficient, Integer monthsToNextStep, LocalDate validFrom, LocalDate validTo) {
        String s = upper(stepCode);
        if (s == null || !STEP.matcher(s).matches()) {
            throw invalid("invalid-step-code", "The step code is 1-20 upper-case letters, digits, '_', '.' or '-'"
                    + " (e.g. B1, BAC_3)");
        }
        if (stepNo == null || stepNo < 1 || stepNo > 99) {
            throw invalid("invalid-step-no", "The step number is 1-99");
        }
        if (type == ScaleType.AMOUNT) {
            if (amount == null || coefficient != null) {
                throw invalid("step-amount-required", "A step of an AMOUNT scale has an amount and no coefficient");
            }
            money(amount, "amount");
        } else {
            if (coefficient == null || amount != null) {
                throw invalid("step-coefficient-required", "A step of a COEFFICIENT scale has a coefficient and no"
                        + " amount");
            }
            if (coefficient.signum() <= 0 || coefficient.stripTrailingZeros().scale() > 4
                    || coefficient.compareTo(new BigDecimal("9999")) >= 0) {
                throw invalid("invalid-coefficient", "The coefficient is positive with at most 4 decimals");
            }
        }
        if (monthsToNextStep != null && (monthsToNextStep < 1 || monthsToNextStep > 240)) {
            throw invalid("invalid-months-to-next-step", "Months to the next step are 1-240");
        }
        period(validFrom, validTo);
        return new StepSpec(gradeId, s, stepNo, amount, coefficient, monthsToNextStep, validFrom, validTo);
    }

    public static BandSpec band(UUID gradeId, UUID legalEntityId, BigDecimal min, BigDecimal mid, BigDecimal max,
            LocalDate validFrom, LocalDate validTo) {
        if (gradeId == null) {
            throw invalid("grade-required", "A band belongs to a Core grade");
        }
        if (min == null || max == null) {
            throw invalid("band-bounds-required", "A band has a minimum and a maximum");
        }
        money(min, "min");
        money(max, "max");
        if (mid != null) {
            money(mid, "mid");
        }
        if (max.compareTo(min) < 0 || (mid != null && (mid.compareTo(min) < 0 || mid.compareTo(max) > 0))) {
            throw invalid("invalid-band", "The band needs min <= mid <= max");
        }
        period(validFrom, validTo);
        return new BandSpec(gradeId, legalEntityId, min, mid, max, validFrom, validTo);
    }

    static void period(LocalDate from, LocalDate to) {
        if (from == null) {
            throw invalid("valid-from-required", "The start date is required");
        }
        if (to != null && !to.isAfter(from)) {
            throw invalid("invalid-period", "The end date (exclusive) is after the start date");
        }
    }

    static void money(BigDecimal v, String field) {
        if (v.signum() < 0 || v.stripTrailingZeros().scale() > 4 || v.precision() - v.scale() > 15) {
            throw invalid("invalid-amount", field + " is a non-negative amount with at most 4 decimals");
        }
    }

    private static ScaleType parse(String raw) {
        try {
            return ScaleType.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("invalid-scale-type", "The scale type is AMOUNT or COEFFICIENT");
        }
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static ApiException invalid(String code, String message) {
        return ApiException.unprocessable(code, message);
    }
}
