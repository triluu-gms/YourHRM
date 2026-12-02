package vn.yourhrm.payroll.internal.domain.component;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Rules of a component version (BR-PAY-001/002/004/012), pure: every method returns a valid value or throws a 422
 * problem. The BR-PAY-002 flags have their own rules in {@link TreatmentRules}.
 *
 * <ul>
 * <li>FIXED needs a default amount; the other methods take none (their amount comes from the formula, variable inputs
 * or the attendance result).
 * <li>FORMULA needs a formula id (DDL {@code component_version_formula_ck}); the other methods take none. Whether the
 * formula exists is checked by the application service (it needs the database).
 * <li>Amounts are {@code numeric(19,4)}: at most 4 decimals and 15 integer digits, never negative (a deduction is a
 * positive amount of a DEDUCTION component).
 * <li>Currency: VND only in Phase 1 (multi-currency is BR-PAY-013, Phase 2).
 * </ul>
 */
public final class VersionRules {

    public static final String CURRENCY_VND = "VND";
    public static final int MAX_PAYSLIP_GROUP = 40;
    public static final int MAX_DISPLAY_ORDER = 9999;

    private static final Pattern PAYSLIP_GROUP = Pattern.compile("^[A-Z0-9_]+$");

    private VersionRules() {
    }

    public static CalcSettings calc(String rawMethod, UUID formulaId, BigDecimal defaultAmount, String rawCurrency,
            String rawRoundingMode, BigDecimal roundingUnit) {
        CalcMethod method = CalcMethod.parse(rawMethod);
        if (method == CalcMethod.FORMULA && formulaId == null) {
            throw Inputs.invalid("formula-required", "A FORMULA component version needs a formula (formulaId)");
        }
        if (method != CalcMethod.FORMULA && formulaId != null) {
            throw Inputs.invalid("formula-not-applicable", "Only a FORMULA component version takes a formula");
        }
        if (method == CalcMethod.FIXED && defaultAmount == null) {
            throw Inputs.invalid("default-amount-required", "A FIXED component version needs a default amount");
        }
        if (method != CalcMethod.FIXED && defaultAmount != null) {
            throw Inputs.invalid("default-amount-not-applicable",
                    "Only a FIXED component version takes a default amount; a " + method
                            + " component gets its amount from " + amountSource(method));
        }
        String currency = Inputs.upperOrNull(rawCurrency);
        if (currency == null) {
            currency = CURRENCY_VND;
        }
        if (!CURRENCY_VND.equals(currency)) {
            throw Inputs.invalid("currency-not-supported", "Only VND is supported (foreign currencies: Phase 2)");
        }
        return new CalcSettings(method, formulaId, defaultAmount == null ? null : money(defaultAmount), currency,
                RoundingRule.of(rawRoundingMode, roundingUnit));
    }

    private static String amountSource(CalcMethod method) {
        return switch (method) {
            case FORMULA -> "its formula";
            case MANUAL, IMPORT -> "variable inputs";
            case ATTENDANCE -> "the attendance result";
            case FIXED -> "its default amount";
        };
    }

    public static PayslipSettings payslip(String rawGroup, Integer displayOrder, Boolean show) {
        String group = Inputs.upperOrNull(rawGroup);
        if (group != null && (group.length() > MAX_PAYSLIP_GROUP || !PAYSLIP_GROUP.matcher(group).matches())) {
            throw Inputs.invalid("invalid-payslip-group", "The payslip group is a code of at most "
                    + MAX_PAYSLIP_GROUP + " upper-case letters, digits or '_'");
        }
        int order = displayOrder == null ? 0 : displayOrder;
        if (order < 0 || order > MAX_DISPLAY_ORDER) {
            throw Inputs.invalid("invalid-display-order", "The display order lies between 0 and " + MAX_DISPLAY_ORDER);
        }
        return new PayslipSettings(group, order, show == null || show);
    }

    /**
     * The whole version of a component of type {@code type}. Rules that span several parts belong here: the flags
     * (built by {@link TreatmentRules}) must suit the component type ({@link TreatmentRules#checkType}). The sources
     * tie no flag to the calculation method, so none is checked against it (e.g. a prorated ATTENDANCE amount is
     * allowed; an open question of US-PAY-010).
     */
    public static VersionSpec spec(ComponentType type, EffectivePeriod period, CalcSettings calc,
            PayslipSettings payslip, TreatmentFlags flags) {
        TreatmentRules.checkType(type, flags);
        return new VersionSpec(period, calc, payslip, flags);
    }

    /** A money amount as stored ({@code numeric(19,4)}): not negative, at most 4 decimals and 15 integer digits. */
    public static BigDecimal money(BigDecimal amount) {
        if (amount.signum() < 0) {
            throw Inputs.invalid("invalid-amount", "An amount cannot be negative");
        }
        BigDecimal a = amount.stripTrailingZeros();
        if (a.scale() > 4 || a.precision() - a.scale() > 15) {
            throw Inputs.invalid("invalid-amount", "An amount has at most 15 integer digits and 4 decimals");
        }
        return a.scale() < 0 ? a.setScale(0) : a;
    }
}
