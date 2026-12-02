package vn.yourhrm.payroll.internal.domain.pit;

import java.util.Set;

/**
 * Legal Parameter Service keys of the partially PIT-exempt allowances (BR-PAY-003, US-PAY-012). Only the key
 * <em>names</em> live in code; every value is read from LPS as of the period date (ADR-0010 / ADR-0025) and every
 * example value is {@code [verify-legal]}.
 *
 * <p>Key format: upper-case dotted segments, as the SaaS DDL {@code legal_param_definition_key_ck} requires
 * ({@code ^[A-Z0-9_]+(\.[A-Z0-9_]+)*$}) and as T&amp;A ({@code LEAVE.PERSONAL.DAYS}) and the shared port
 * ({@code MIN_WAGE.REGION_MAP}) use. People's keys are still lower-case; that conflict is not Payroll's to settle.
 */
public final class PitCapKeys {

    private PitCapKeys() {
    }

    /**
     * Mid-shift meal allowance paid in cash (ăn giữa ca): monthly exempt cap in VND, a number (example 730000)
     * {@code [verify-legal]}. Component cap period MONTH.
     */
    public static final String MEAL_MONTHLY = "PIT.EXEMPT.MEAL_MONTHLY";

    /**
     * Uniform paid in cash (đồng phục): yearly exempt cap in VND, a number (example 5000000), tracked year to date
     * {@code [verify-legal]}. Component cap period YEAR.
     */
    public static final String UNIFORM_YEARLY = "PIT.EXEMPT.UNIFORM_YEARLY";

    /**
     * Employer-paid housing (nhà ở): the taxable part is at most this percentage of the other taxable income of the
     * month (housing excluded), a number of percent (example 15) {@code [verify-legal]}. Not an amount cap: a
     * component whose {@code pit_cap_param_key} is one of {@link #TAXABLE_SHARE_KEYS} follows the housing rule.
     */
    public static final String HOUSING_TAXABLE_MAX_PCT = "PIT.HOUSING.TAXABLE_MAX_PCT";

    /**
     * Keys whose value is a maximum taxable share (percent of the other taxable income) instead of an exempt amount.
     * This is how a component is recognised as the housing kind while {@code pay.component_version} has no column for
     * the cap kind (proposed DDL change: {@code pit_cap_kind AMOUNT | TAXABLE_SHARE_OF_OTHER_INCOME}).
     */
    public static final Set<String> TAXABLE_SHARE_KEYS = Set.of(HOUSING_TAXABLE_MAX_PCT);

    /** Whether a component with this cap key follows the housing rule (taxable share of the other income). */
    public static boolean isTaxableShareKey(String key) {
        return key != null && TAXABLE_SHARE_KEYS.contains(key);
    }
}
