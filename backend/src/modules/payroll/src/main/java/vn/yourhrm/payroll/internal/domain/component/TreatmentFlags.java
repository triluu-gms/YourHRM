package vn.yourhrm.payroll.internal.domain.component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * The independent per-component flags of BR-PAY-002 (US-PAY-010): PIT treatment, the contribution and downstream
 * bases, proration and gross/net. PIT and SI treatment are independent: a phone allowance can be PIT-exempt and still
 * be in the SI basis. Legal caps are referenced by an LPS parameter key, never a number. Built through
 * {@link TreatmentRules}; {@link #DEFAULT} equals the DDL defaults.
 */
public record TreatmentFlags(Pit pit, Bases bases, Proration proration, GrossNet grossNet) {

    /** TAXABLE, in no basis, not prorated, both GROSS and NET, not net-guaranteed (the DDL defaults). */
    public static final TreatmentFlags DEFAULT = new TreatmentFlags(new Pit(PitTreatment.TAXABLE, null, null, null),
            new Bases(false, false, false, false, false, false), new Proration(false, null, null, null),
            new GrossNet(GrossNetScope.BOTH, false));

    /**
     * PIT treatment (BR-PAY-002/003). A PARTIAL_EXEMPT cap is an LPS parameter key (legal cap, e.g. meals) and / or a
     * company-policy amount (phone, fuel), with the period it applies to.
     */
    public record Pit(PitTreatment treatment, String capParamKey, BigDecimal capAmount, PitCapPeriod capPeriod) {
    }

    /**
     * The bases a component counts towards: compulsory-insurance salary (BR-PAY-041), the trade-union fund KPCĐ
     * (BR-PAY-046), the 13th-month salary, leave payment (BR-PAY-031), severance (BR-PAY-077/078) and the overtime
     * hourly rate (BR-PAY-026).
     */
    public record Bases(boolean si, boolean tradeUnion, boolean thirteenthMonth, boolean leavePay, boolean severance,
            boolean otRate) {

        /** The API names of the bases that are set, in a stable order. */
        public List<String> setNames() {
            List<String> names = new ArrayList<>();
            if (si) {
                names.add("siBasis");
            }
            if (tradeUnion) {
                names.add("tuBasis");
            }
            if (thirteenthMonth) {
                names.add("thirteenthMonthBasis");
            }
            if (leavePay) {
                names.add("leavePayBasis");
            }
            if (severance) {
                names.add("severanceBasis");
            }
            if (otRate) {
                names.add("otRateBasis");
            }
            return names;
        }
    }

    /**
     * Proration for part-period employees and unpaid absence (BR-PAY-022/023): a prorated component has a basis; a
     * non-prorated one may have a rule (FULL / NONE / THRESHOLD with a number of paid days).
     */
    public record Proration(boolean prorated, ProrationBasis basis, NonProratedRule nonProratedRule,
            BigDecimal thresholdDays) {
    }

    /**
     * Gross/net scope (BR-PAY-002/020) and whether the component is net-guaranteed in NET agreements (the fixed P1 net
     * scope, R2-19; the per-employee scope of BR-PAY-021 is Phase 2).
     */
    public record GrossNet(GrossNetScope scope, boolean netGuaranteed) {
    }
}
