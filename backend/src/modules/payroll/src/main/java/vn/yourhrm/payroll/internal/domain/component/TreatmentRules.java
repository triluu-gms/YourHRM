package vn.yourhrm.payroll.internal.domain.component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.Bases;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.GrossNet;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.Pit;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.Proration;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Rules of the BR-PAY-002 flags (US-PAY-010), pure: every method returns a valid value or throws a 422 problem. An
 * omitted value takes the DDL default (TAXABLE, BOTH, every boolean false). The checks run before the DDL CHECK
 * constraints and are at least as strict.
 *
 * <ul>
 * <li>PIT: PARTIAL_EXEMPT needs a cap (an LPS parameter key and / or a company-policy amount) and a cap period;
 * TAXABLE and EXEMPT take no cap fields. The cap amount is a positive {@code numeric(19,4)}; the key is a dotted
 * LPS key (resolved by the calculation, US-PAY-012 / US-PAY-024, not here).
 * <li>Proration: a prorated component needs a basis and takes no non-prorated rule; a non-prorated one takes no
 * basis. THRESHOLD needs a number of paid days (0 &lt; days &lt;= 31, 2 decimals); FULL / NONE take none.
 * <li>Gross/net: a net guarantee needs the NET or BOTH scope.
 * <li>Type ({@link #notApplicableToType}): the salary bases and the net guarantee belong to amounts paid to the
 * employee (EARNING, ALLOWANCE) only.
 * </ul>
 * PIT and SI stay independent: no rule ties the PIT treatment to any basis flag.
 */
public final class TreatmentRules {

    /**
     * An LPS parameter key: dotted segments of letters, digits or '_', one case throughout (the SaaS DDL
     * {@code legal_param_definition_key_ck} is upper-case, keys in use are lower-case), at least two segments.
     */
    static final Pattern PARAM_KEY = Pattern
            .compile("^(?:[A-Z0-9_]+(?:\\.[A-Z0-9_]+)+|[a-z0-9_]+(?:\\.[a-z0-9_]+)+)$");

    public static final int MAX_PARAM_KEY = 100;

    /** A month has at most 31 days (monthly pay periods only in Phase 1). */
    public static final BigDecimal MAX_THRESHOLD_DAYS = new BigDecimal("31");

    /** Component types whose amount is paid to the employee as salary. */
    static final Set<ComponentType> PAID_TYPES = Set.of(ComponentType.EARNING, ComponentType.ALLOWANCE);

    private TreatmentRules() {
    }

    public static Pit pit(String rawTreatment, String rawCapParamKey, BigDecimal capAmount, String rawCapPeriod) {
        PitTreatment treatment = Inputs.upperOrNull(rawTreatment) == null ? PitTreatment.TAXABLE
                : PitTreatment.parse(rawTreatment);
        String key = Inputs.textOrNull(rawCapParamKey);
        PitCapPeriod period = Inputs.upperOrNull(rawCapPeriod) == null ? null : PitCapPeriod.parse(rawCapPeriod);
        if (treatment != PitTreatment.PARTIAL_EXEMPT) {
            if (key != null || capAmount != null || period != null) {
                throw Inputs.invalid("pit-cap-not-applicable", "Only a PARTIAL_EXEMPT component has a PIT cap (cap"
                        + " parameter key, cap amount, cap period); this one is " + treatment);
            }
            return new Pit(treatment, null, null, null);
        }
        if (key == null && capAmount == null) {
            throw Inputs.invalid("pit-cap-required", "A PARTIAL_EXEMPT component needs a cap: the legal parameter key"
                    + " (pitCapParamKey, e.g. PIT.EXEMPT.MEAL_MONTHLY) or a company-policy amount (pitCapAmount)");
        }
        if (period == null) {
            throw Inputs.invalid("pit-cap-period-required",
                    "A PARTIAL_EXEMPT component needs the period of its cap (pitCapPeriod MONTH or YEAR)");
        }
        return new Pit(treatment, key == null ? null : paramKey(key), capAmount == null ? null : capAmount(capAmount),
                period);
    }

    private static String paramKey(String key) {
        if (key.length() > MAX_PARAM_KEY || !PARAM_KEY.matcher(key).matches()) {
            throw Inputs.invalid("invalid-pit-cap-param-key", "The PIT cap is a legal parameter key of at most "
                    + MAX_PARAM_KEY + " characters: dotted segments of letters, digits or '_' in one case (e.g."
                    + " PIT.EXEMPT.MEAL_MONTHLY), never a number");
        }
        return key;
    }

    private static BigDecimal capAmount(BigDecimal amount) {
        if (amount.signum() <= 0) {
            throw Inputs.invalid("invalid-pit-cap-amount",
                    "The PIT cap amount is positive (a component without exemption is TAXABLE)");
        }
        try {
            return VersionRules.money(amount);
        } catch (ApiException e) {
            throw Inputs.invalid("invalid-pit-cap-amount", "The PIT cap amount has at most 15 integer digits and 4"
                    + " decimals");
        }
    }

    public static Bases bases(Boolean si, Boolean tradeUnion, Boolean thirteenthMonth, Boolean leavePay,
            Boolean severance, Boolean otRate) {
        return new Bases(on(si), on(tradeUnion), on(thirteenthMonth), on(leavePay), on(severance), on(otRate));
    }

    public static Proration proration(Boolean prorated, String rawBasis, String rawRule, BigDecimal thresholdDays) {
        boolean p = on(prorated);
        ProrationBasis basis = Inputs.upperOrNull(rawBasis) == null ? null : ProrationBasis.parse(rawBasis);
        NonProratedRule rule = Inputs.upperOrNull(rawRule) == null ? null : NonProratedRule.parse(rawRule);
        if (p) {
            if (basis == null) {
                throw Inputs.invalid("proration-basis-required",
                        "A prorated component needs a proration basis (STD_DAYS, STD_HOURS or CALENDAR_DAYS)");
            }
            if (rule != null || thresholdDays != null) {
                throw Inputs.invalid("non-prorated-rule-not-applicable",
                        "A prorated component takes no non-prorated rule nor threshold");
            }
            return new Proration(true, basis, null, null);
        }
        if (basis != null) {
            throw Inputs.invalid("proration-basis-not-applicable",
                    "Only a prorated component (prorated = true) has a proration basis");
        }
        if (rule == NonProratedRule.THRESHOLD) {
            if (thresholdDays == null) {
                throw Inputs.invalid("non-prorated-threshold-required",
                        "The THRESHOLD rule needs the number of paid days from which the component is paid in full"
                                + " (nonProratedThresholdDays)");
            }
            return new Proration(false, null, rule, thresholdDays(thresholdDays));
        }
        if (thresholdDays != null) {
            throw Inputs.invalid("non-prorated-threshold-not-applicable",
                    "Only the THRESHOLD non-prorated rule takes a number of days");
        }
        return new Proration(false, null, rule, null);
    }

    private static BigDecimal thresholdDays(BigDecimal days) {
        BigDecimal d = days.stripTrailingZeros();
        if (d.signum() <= 0 || d.compareTo(MAX_THRESHOLD_DAYS) > 0 || d.scale() > 2) {
            throw Inputs.invalid("invalid-non-prorated-threshold",
                    "The threshold is a number of days above 0 and at most 31, with at most 2 decimals");
        }
        return d.scale() < 0 ? d.setScale(0) : d;
    }

    public static GrossNet grossNet(String rawScope, Boolean netGuaranteed) {
        GrossNetScope scope = Inputs.upperOrNull(rawScope) == null ? GrossNetScope.BOTH
                : GrossNetScope.parse(rawScope);
        boolean guaranteed = on(netGuaranteed);
        if (guaranteed && scope == GrossNetScope.GROSS) {
            throw Inputs.invalid("net-guarantee-not-applicable",
                    "A component limited to GROSS agreements cannot be net-guaranteed; use scope NET or BOTH");
        }
        return new GrossNet(scope, guaranteed);
    }

    public static TreatmentFlags flags(Pit pit, Bases bases, Proration proration, GrossNet grossNet) {
        return new TreatmentFlags(pit, bases, proration, grossNet);
    }

    /**
     * The flags (API names) that a component of {@code type} cannot carry: the salary bases (SI BR-PAY-041, KPCĐ
     * BR-PAY-046, 13th month, leave pay BR-PAY-031, severance BR-PAY-078, OT rate BR-PAY-026) and the net guarantee
     * (BR-PAY-020/021) concern salary paid to the employee, so a DEDUCTION, EMPLOYER_CONTRIBUTION or INFORMATION
     * component carries none of them. PIT treatment, proration and the gross/net scope are allowed for every type
     * (e.g. an employer-paid benefit in kind is taxable, BR-PAY-062).
     */
    public static List<String> notApplicableToType(ComponentType type, TreatmentFlags flags) {
        if (PAID_TYPES.contains(type)) {
            return List.of();
        }
        List<String> names = new ArrayList<>(flags.bases().setNames());
        if (flags.grossNet().netGuaranteed()) {
            names.add("netGuaranteed");
        }
        return names;
    }

    /** Refuses flags the component type cannot carry (422 {@code flag-not-applicable-to-type}, naming them). */
    public static void checkType(ComponentType type, TreatmentFlags flags) {
        List<String> wrong = notApplicableToType(type, flags);
        if (!wrong.isEmpty()) {
            throw ApiException.unprocessable("flag-not-applicable-to-type", "A " + type + " component is not salary"
                    + " paid to the employee and cannot carry " + String.join(", ", wrong)
                    + " (only EARNING and ALLOWANCE components count towards a salary basis or are net-guaranteed)",
                    Map.of("flags", wrong));
        }
    }

    private static boolean on(Boolean b) {
        return Boolean.TRUE.equals(b);
    }
}
