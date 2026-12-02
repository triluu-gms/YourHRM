package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.component.CalcSettings;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.component.GrossNetScope;
import vn.yourhrm.payroll.internal.domain.component.NonProratedRule;
import vn.yourhrm.payroll.internal.domain.component.PayslipSettings;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.component.ProrationBasis;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.Bases;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.GrossNet;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.Pit;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags.Proration;
import vn.yourhrm.payroll.internal.domain.component.TreatmentRules;
import vn.yourhrm.payroll.internal.domain.component.VersionRules;
import vn.yourhrm.payroll.internal.domain.component.VersionSpec;
import vn.yourhrm.shared.common.error.ApiException;

/** BR-PAY-002 (US-PAY-010): the independent per-component flags and their invalid combinations (pure domain). */
class TreatmentFlagsTest {

    static BigDecimal n(String s) {
        return new BigDecimal(s);
    }

    static String problem(Runnable r) {
        try {
            r.run();
        } catch (ApiException e) {
            assertThat(e.status().value()).isEqualTo(422);
            return e.code();
        }
        throw new AssertionError("no problem raised");
    }

    static final Bases NO_BASES = TreatmentRules.bases(null, null, null, null, null, null);
    static final Proration NOT_PRORATED = TreatmentRules.proration(null, null, null, null);
    static final GrossNet BOTH = TreatmentRules.grossNet(null, null);

    static TreatmentFlags flags(Pit pit, Bases bases, Proration proration, GrossNet grossNet) {
        return TreatmentRules.flags(pit, bases, proration, grossNet);
    }

    static TreatmentFlags withBases(Bases bases) {
        return flags(TreatmentRules.pit(null, null, null, null), bases, NOT_PRORATED, BOTH);
    }

    @Test
    void omittedValuesAreTheDdlDefaults() {
        assertThat(flags(TreatmentRules.pit(null, null, null, null), NO_BASES, NOT_PRORATED, BOTH))
                .isEqualTo(TreatmentFlags.DEFAULT);
        assertThat(TreatmentFlags.DEFAULT.pit().treatment()).isEqualTo(PitTreatment.TAXABLE);
        assertThat(TreatmentFlags.DEFAULT.grossNet().scope()).isEqualTo(GrossNetScope.BOTH);
        assertThat(TreatmentFlags.DEFAULT.bases().setNames()).isEmpty();
    }

    @Nested
    class PitTreatmentRules {

        @Test
        void taxableAndExemptCarryNoCap() {
            assertThat(TreatmentRules.pit("exempt", " ", null, "")).isEqualTo(new Pit(PitTreatment.EXEMPT, null,
                    null, null));
            assertThat(problem(() -> TreatmentRules.pit("TAXABLE", "PIT.EXEMPT.MEAL_MONTHLY", null, null)))
                    .isEqualTo("pit-cap-not-applicable");
            assertThat(problem(() -> TreatmentRules.pit("EXEMPT", null, n("1000"), null)))
                    .isEqualTo("pit-cap-not-applicable");
            assertThat(problem(() -> TreatmentRules.pit(null, null, null, "MONTH")))
                    .isEqualTo("pit-cap-not-applicable");
            assertThat(problem(() -> TreatmentRules.pit("FREE", null, null, null))).isEqualTo("invalid-pit-treatment");
        }

        @Test
        void partialExemptionNeedsACapAndAPeriod() {
            // a legal cap by LPS key (meal allowance, monthly)
            assertThat(TreatmentRules.pit("partial_exempt", " PIT.EXEMPT.MEAL_MONTHLY ", null, "month"))
                    .isEqualTo(new Pit(PitTreatment.PARTIAL_EXEMPT, "PIT.EXEMPT.MEAL_MONTHLY", null,
                            PitCapPeriod.MONTH));
            // a company-policy amount (phone), and a yearly cap (uniform, YTD)
            assertThat(TreatmentRules.pit("PARTIAL_EXEMPT", null, n("500000.00"), "MONTH").capAmount())
                    .hasToString("500000");
            assertThat(TreatmentRules.pit("PARTIAL_EXEMPT", "PIT.EXEMPT.UNIFORM_YEARLY", null, "YEAR").capPeriod())
                    .isEqualTo(PitCapPeriod.YEAR);
            // both a legal key and a company amount: allowed (US-PAY-012 decides how they combine)
            assertThat(TreatmentRules.pit("PARTIAL_EXEMPT", "PIT.EXEMPT.MEAL_MONTHLY", n("700000"), "MONTH")
                    .capAmount()).isEqualByComparingTo("700000");

            assertThat(problem(() -> TreatmentRules.pit("PARTIAL_EXEMPT", null, null, "MONTH")))
                    .isEqualTo("pit-cap-required");
            assertThat(problem(() -> TreatmentRules.pit("PARTIAL_EXEMPT", "PIT.EXEMPT.MEAL_MONTHLY", null, null)))
                    .isEqualTo("pit-cap-period-required");
            assertThat(problem(() -> TreatmentRules.pit("PARTIAL_EXEMPT", "PIT.EXEMPT.MEAL_MONTHLY", null, "WEEK")))
                    .isEqualTo("invalid-pit-cap-period");
        }

        @Test
        void theCapAmountIsAPositiveNumeric19x4() {
            assertThat(problem(() -> TreatmentRules.pit("PARTIAL_EXEMPT", null, n("0"), "MONTH")))
                    .isEqualTo("invalid-pit-cap-amount");
            assertThat(problem(() -> TreatmentRules.pit("PARTIAL_EXEMPT", null, n("-1"), "MONTH")))
                    .isEqualTo("invalid-pit-cap-amount");
            assertThat(problem(() -> TreatmentRules.pit("PARTIAL_EXEMPT", null, n("0.00001"), "MONTH")))
                    .isEqualTo("invalid-pit-cap-amount");
            assertThat(problem(() -> TreatmentRules.pit("PARTIAL_EXEMPT", null, n("1234567890123456"), "MONTH")))
                    .isEqualTo("invalid-pit-cap-amount");
        }

        @Test
        void theCapKeyIsADottedLpsKeyNeverANumber() {
            assertThat(TreatmentRules.pit("PARTIAL_EXEMPT", "pit.exempt.meal_monthly", null, "MONTH").capParamKey())
                    .isEqualTo("pit.exempt.meal_monthly"); // the case is kept: LPS keys are case-sensitive
            for (String bad : List.of("730000", "MEAL", "PIT.EXEMPT.", ".PIT", "PIT..MEAL", "PIT.exempt.MEAL",
                    "PIT EXEMPT.MEAL", "PIT-EXEMPT.MEAL", "PIT." + "A".repeat(100))) {
                assertThat(problem(() -> TreatmentRules.pit("PARTIAL_EXEMPT", bad, null, "MONTH")))
                        .as(bad).isEqualTo("invalid-pit-cap-param-key");
            }
        }
    }

    @Nested
    class ProrationRules {

        @Test
        void aProratedComponentNeedsABasis() {
            assertThat(TreatmentRules.proration(true, "std_days", null, null))
                    .isEqualTo(new Proration(true, ProrationBasis.STD_DAYS, null, null));
            assertThat(TreatmentRules.proration(true, "STD_HOURS", null, null).basis())
                    .isEqualTo(ProrationBasis.STD_HOURS);
            assertThat(TreatmentRules.proration(true, "CALENDAR_DAYS", null, null).basis())
                    .isEqualTo(ProrationBasis.CALENDAR_DAYS);
            assertThat(problem(() -> TreatmentRules.proration(true, null, null, null)))
                    .isEqualTo("proration-basis-required");
            assertThat(problem(() -> TreatmentRules.proration(true, "WORK_DAYS", null, null)))
                    .isEqualTo("invalid-proration-basis");
        }

        @Test
        void aProratedComponentHasNoNonProratedRule() {
            assertThat(problem(() -> TreatmentRules.proration(true, "STD_DAYS", "FULL", null)))
                    .isEqualTo("non-prorated-rule-not-applicable");
            assertThat(problem(() -> TreatmentRules.proration(true, "STD_DAYS", null, n("15"))))
                    .isEqualTo("non-prorated-rule-not-applicable");
        }

        @Test
        void aNonProratedComponentHasNoBasisAndMayHaveARule() {
            assertThat(problem(() -> TreatmentRules.proration(false, "STD_DAYS", null, null)))
                    .isEqualTo("proration-basis-not-applicable");
            assertThat(problem(() -> TreatmentRules.proration(null, "STD_DAYS", null, null)))
                    .isEqualTo("proration-basis-not-applicable");
            assertThat(TreatmentRules.proration(false, null, "full", null))
                    .isEqualTo(new Proration(false, null, NonProratedRule.FULL, null));
            assertThat(TreatmentRules.proration(false, null, "NONE", null).nonProratedRule())
                    .isEqualTo(NonProratedRule.NONE);
            assertThat(TreatmentRules.proration(false, null, null, null).nonProratedRule()).isNull();
            assertThat(problem(() -> TreatmentRules.proration(false, null, "HALF", null)))
                    .isEqualTo("invalid-non-prorated-rule");
        }

        @Test
        void thresholdNeedsDaysAndOnlyThresholdTakesThem() {
            assertThat(TreatmentRules.proration(false, null, "THRESHOLD", n("15.00")))
                    .isEqualTo(new Proration(false, null, NonProratedRule.THRESHOLD, n("15")));
            assertThat(TreatmentRules.proration(false, null, "THRESHOLD", n("13.5")).thresholdDays())
                    .isEqualByComparingTo("13.5");
            assertThat(problem(() -> TreatmentRules.proration(false, null, "THRESHOLD", null)))
                    .isEqualTo("non-prorated-threshold-required");
            assertThat(problem(() -> TreatmentRules.proration(false, null, "FULL", n("15"))))
                    .isEqualTo("non-prorated-threshold-not-applicable");
            assertThat(problem(() -> TreatmentRules.proration(false, null, null, n("15"))))
                    .isEqualTo("non-prorated-threshold-not-applicable");
            for (String bad : List.of("0", "-1", "31.01", "40", "10.125")) {
                assertThat(problem(() -> TreatmentRules.proration(false, null, "THRESHOLD", n(bad))))
                        .as(bad).isEqualTo("invalid-non-prorated-threshold");
            }
            assertThat(TreatmentRules.proration(false, null, "THRESHOLD", n("31")).thresholdDays())
                    .isEqualByComparingTo("31");
        }
    }

    @Nested
    class GrossNetRules {

        @Test
        void netGuaranteeNeedsNetOrBothScope() {
            assertThat(TreatmentRules.grossNet("net", true)).isEqualTo(new GrossNet(GrossNetScope.NET, true));
            assertThat(TreatmentRules.grossNet(null, true)).isEqualTo(new GrossNet(GrossNetScope.BOTH, true));
            assertThat(TreatmentRules.grossNet("GROSS", false).scope()).isEqualTo(GrossNetScope.GROSS);
            assertThat(problem(() -> TreatmentRules.grossNet("GROSS", true))).isEqualTo("net-guarantee-not-applicable");
            assertThat(problem(() -> TreatmentRules.grossNet("GROSS_UP", null))).isEqualTo("invalid-gross-net-scope");
        }
    }

    @Nested
    class Independence {

        @Test
        void pitExemptCanBeInTheSiBasis() {
            // BR-PAY-002 note: a phone allowance can be PIT-exempt and still count towards SI
            TreatmentFlags phone = flags(TreatmentRules.pit("EXEMPT", null, null, null),
                    TreatmentRules.bases(true, true, null, null, null, null), NOT_PRORATED, BOTH);
            assertThat(phone.pit().treatment()).isEqualTo(PitTreatment.EXEMPT);
            assertThat(phone.bases().si()).isTrue();
            assertThat(spec(ComponentType.ALLOWANCE, phone).flags()).isEqualTo(phone);
        }

        @Test
        void taxableCanBeOutsideEveryBasisAndPartialExemptInsideAll() {
            TreatmentFlags bonus = flags(TreatmentRules.pit("TAXABLE", null, null, null), NO_BASES,
                    NOT_PRORATED, TreatmentRules.grossNet("GROSS", false));
            assertThat(spec(ComponentType.EARNING, bonus).flags().bases().setNames()).isEmpty();
            TreatmentFlags meal = flags(TreatmentRules.pit("PARTIAL_EXEMPT", "PIT.EXEMPT.MEAL_MONTHLY", null, "MONTH"),
                    TreatmentRules.bases(true, true, true, true, true, true),
                    TreatmentRules.proration(true, "STD_DAYS", null, null), TreatmentRules.grossNet("NET", true));
            assertThat(spec(ComponentType.ALLOWANCE, meal).flags().bases().setNames()).containsExactly("siBasis",
                    "tuBasis", "thirteenthMonthBasis", "leavePayBasis", "severanceBasis", "otRateBasis");
        }
    }

    @Nested
    class ComponentTypes {

        @Test
        void onlyPaidSalaryCountsTowardsABasisOrIsNetGuaranteed() {
            for (ComponentType t : List.of(ComponentType.DEDUCTION, ComponentType.EMPLOYER_CONTRIBUTION,
                    ComponentType.INFORMATION)) {
                assertThat(problem(() -> spec(t, withBases(TreatmentRules.bases(true, null, null, null, null, null)))))
                        .as(t.name()).isEqualTo("flag-not-applicable-to-type");
                assertThat(problem(() -> spec(t, withBases(TreatmentRules.bases(null, true, null, null, null, null)))))
                        .isEqualTo("flag-not-applicable-to-type");
                assertThat(problem(() -> spec(t, withBases(TreatmentRules.bases(null, null, true, null, null, null)))))
                        .isEqualTo("flag-not-applicable-to-type");
                assertThat(problem(() -> spec(t, withBases(TreatmentRules.bases(null, null, null, true, null, null)))))
                        .isEqualTo("flag-not-applicable-to-type");
                assertThat(problem(() -> spec(t, withBases(TreatmentRules.bases(null, null, null, null, true, null)))))
                        .isEqualTo("flag-not-applicable-to-type");
                assertThat(problem(() -> spec(t, withBases(TreatmentRules.bases(null, null, null, null, null, true)))))
                        .isEqualTo("flag-not-applicable-to-type");
                assertThat(problem(() -> spec(t, flags(TreatmentRules.pit(null, null, null, null), NO_BASES,
                        NOT_PRORATED, TreatmentRules.grossNet("NET", true))))).isEqualTo("flag-not-applicable-to-type");
            }
        }

        @Test
        void theRefusalNamesTheFlags() {
            TreatmentFlags f = flags(TreatmentRules.pit(null, null, null, null),
                    TreatmentRules.bases(true, null, null, null, true, null), NOT_PRORATED,
                    TreatmentRules.grossNet(null, true));
            assertThat(TreatmentRules.notApplicableToType(ComponentType.DEDUCTION, f))
                    .containsExactly("siBasis", "severanceBasis", "netGuaranteed");
            assertThat(TreatmentRules.notApplicableToType(ComponentType.EARNING, f)).isEmpty();
            try {
                spec(ComponentType.DEDUCTION, f);
                throw new AssertionError("no problem raised");
            } catch (ApiException e) {
                assertThat(e.properties()).containsEntry("flags", List.of("siBasis", "severanceBasis",
                        "netGuaranteed"));
            }
        }

        @Test
        void pitProrationAndScopeAreAllowedForEveryType() {
            // e.g. an employer-paid benefit in kind is taxable (BR-PAY-062); a fixed deduction may be prorated
            TreatmentFlags f = flags(TreatmentRules.pit("PARTIAL_EXEMPT", null, n("1000000"), "MONTH"), NO_BASES,
                    TreatmentRules.proration(true, "STD_DAYS", null, null), TreatmentRules.grossNet("GROSS", false));
            for (ComponentType t : ComponentType.values()) {
                assertThat(spec(t, f).flags()).isEqualTo(f);
                assertThat(spec(t, TreatmentFlags.DEFAULT).flags()).isEqualTo(TreatmentFlags.DEFAULT);
            }
        }
    }

    static VersionSpec spec(ComponentType type, TreatmentFlags flags) {
        EffectivePeriod period = new EffectivePeriod(LocalDate.parse("2027-01-01"), null);
        CalcSettings calc = VersionRules.calc("MANUAL", null, null, null, null, null);
        PayslipSettings payslip = VersionRules.payslip(null, null, null);
        return VersionRules.spec(type, period, calc, payslip, flags);
    }
}
