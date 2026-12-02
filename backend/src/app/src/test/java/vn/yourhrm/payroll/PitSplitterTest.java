package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.pit.PitCapKeys;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.AmountCap;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.FullyExempt;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.FullyTaxable;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.TaxableShareOfOtherIncome;
import vn.yourhrm.payroll.internal.domain.pit.PitExemptions;
import vn.yourhrm.payroll.internal.domain.pit.PitPresets;
import vn.yourhrm.payroll.internal.domain.pit.PitSplit;
import vn.yourhrm.payroll.internal.domain.pit.PitSplitter;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * BR-PAY-003 (US-PAY-012): the deterministic split of a component amount into PIT-exempt and taxable parts, and the
 * combination of the legal and company caps (pure domain). Values are the BRD examples, all {@code [verify-legal]}.
 */
class PitSplitterTest {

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

    static void parts(PitSplit s, String exempt, String taxable) {
        assertThat(s.exempt()).isEqualByComparingTo(exempt);
        assertThat(s.taxable()).isEqualByComparingTo(taxable);
        assertThat(s.exempt().add(s.taxable())).isEqualByComparingTo(s.amount());
        assertThat(s.exempt().signum()).isGreaterThanOrEqualTo(0);
        assertThat(s.taxable().signum()).isGreaterThanOrEqualTo(0);
    }

    static final PitExemption MEAL = new AmountCap(n("730000"), PitCapPeriod.MONTH);
    static final PitExemption UNIFORM = new AmountCap(n("5000000"), PitCapPeriod.YEAR);
    static final PitExemption HOUSING = new TaxableShareOfOtherIncome(n("15"));

    @Nested
    class PassThrough {

        @Test
        void taxableIsAllTaxable() {
            PitSplit s = PitSplitter.split(new FullyTaxable(), n("1234567.5"), null, null);
            parts(s, "0", "1234567.5");
            assertThat(s.capRemainingBefore()).isNull();
            assertThat(s.usedInPeriodAfter()).isNull();
            assertThat(s.taxableLimit()).isNull();
        }

        @Test
        void exemptIsAllExempt() {
            parts(PitSplitter.split(new FullyExempt(), n("900000"), n("123"), null), "900000", "0");
        }

        @Test
        void usedInPeriodAndOtherIncomeAreIgnored() {
            parts(PitSplitter.split(new FullyTaxable(), n("10"), n("99999999"), n("1")), "0", "10");
        }
    }

    @Nested
    class MonthlyCap {

        @Test
        void belowTheCapIsExempt() {
            PitSplit s = PitSplitter.split(MEAL, n("500000"), null, null);
            parts(s, "500000", "0");
            assertThat(s.capRemainingBefore()).isEqualByComparingTo("730000");
            assertThat(s.usedInPeriodAfter()).isEqualByComparingTo("500000");
        }

        @Test
        void exactlyAtTheCapIsExempt() {
            parts(PitSplitter.split(MEAL, n("730000"), null, null), "730000", "0");
        }

        @Test
        void overTheCapTheExcessIsTaxable() {
            parts(PitSplitter.split(MEAL, n("730000.0001"), null, null), "730000", "0.0001");
            parts(PitSplitter.split(MEAL, n("1000000"), null, null), "730000", "270000");
        }

        @Test
        void aSecondRunOfTheMonthUsesWhatIsLeft() {
            PitSplit s = PitSplitter.split(MEAL, n("400000"), n("500000"), null);
            parts(s, "230000", "170000");
            assertThat(s.capRemainingBefore()).isEqualByComparingTo("230000");
            assertThat(s.usedInPeriodAfter()).isEqualByComparingTo("730000");
        }

        @Test
        void zeroAmountSplitsIntoZeros() {
            PitSplit s = PitSplitter.split(MEAL, BigDecimal.ZERO, null, null);
            parts(s, "0", "0");
            assertThat(s.usedInPeriodAfter()).isEqualByComparingTo("0");
        }

        @Test
        void resultsAreNeverInExponentForm() {
            PitSplit s = PitSplitter.split(MEAL, n("1000000.00"), null, null);
            assertThat(s.exempt().toString()).isEqualTo("730000");
            assertThat(s.taxable().toString()).isEqualTo("270000");
        }
    }

    @Nested
    class YearlyCapWithYearToDate {

        @Test
        void firstPaymentBelowTheYearlyCap() {
            PitSplit s = PitSplitter.split(UNIFORM, n("3000000"), BigDecimal.ZERO, null);
            parts(s, "3000000", "0");
            assertThat(s.usedInPeriodAfter()).isEqualByComparingTo("3000000");
        }

        @Test
        void theYearToDateCrossesTheCapInThisMonth() {
            PitSplit s = PitSplitter.split(UNIFORM, n("3000000"), n("3000000"), null);
            parts(s, "2000000", "1000000");
            assertThat(s.capRemainingBefore()).isEqualByComparingTo("2000000");
            assertThat(s.usedInPeriodAfter()).isEqualByComparingTo("5000000");
        }

        @Test
        void yearToDateExactlyAtTheCapLeavesNothing() {
            PitSplit s = PitSplitter.split(UNIFORM, n("1"), n("5000000"), null);
            parts(s, "0", "1");
            assertThat(s.capRemainingBefore()).isEqualByComparingTo("0");
            assertThat(s.usedInPeriodAfter()).isEqualByComparingTo("5000000");
        }

        @Test
        void reachingTheCapExactlyIsStillExempt() {
            parts(PitSplitter.split(UNIFORM, n("2000000"), n("3000000"), null), "2000000", "0");
        }

        @Test
        void aCapLoweredMidYearNeverGivesANegativeExemption() {
            // 6,000,000 used under an earlier, higher cap; the cap now in force is 5,000,000
            PitSplit s = PitSplitter.split(UNIFORM, n("500000"), n("6000000"), null);
            parts(s, "0", "500000");
            assertThat(s.capRemainingBefore()).isEqualByComparingTo("0");
            assertThat(s.usedInPeriodAfter()).isEqualByComparingTo("6000000");
        }
    }

    @Nested
    class Housing {

        @Test
        void taxablePartLimitedToTheShareOfOtherIncome() {
            // other taxable 20,000,000 x 15% = 3,000,000 taxable at most; housing 5,000,000
            PitSplit s = PitSplitter.split(HOUSING, n("5000000"), null, n("20000000"));
            parts(s, "2000000", "3000000");
            assertThat(s.taxableLimit()).isEqualByComparingTo("3000000");
            assertThat(s.usedInPeriodAfter()).isNull();
        }

        @Test
        void housingBelowTheShareIsAllTaxable() {
            parts(PitSplitter.split(HOUSING, n("2000000"), null, n("20000000")), "0", "2000000");
        }

        @Test
        void exactlyAtTheShare() {
            parts(PitSplitter.split(HOUSING, n("3000000"), null, n("20000000")), "0", "3000000");
        }

        @Test
        void noOtherIncomeMakesHousingExempt() {
            parts(PitSplitter.split(HOUSING, n("5000000"), null, BigDecimal.ZERO), "5000000", "0");
        }

        @Test
        void theShareIsRoundedHalfUpToFourDecimals() {
            PitSplit down = PitSplitter.split(HOUSING, n("10"), null, n("1.0003")); // 0.150045 -> 0.1500
            assertThat(down.taxableLimit()).isEqualByComparingTo("0.1500");
            PitSplit half = PitSplitter.split(HOUSING, n("10"), null, n("0.001")); // 0.00015 -> 0.0002 (half up)
            assertThat(half.taxableLimit()).isEqualByComparingTo("0.0002");
            parts(half, "9.9998", "0.0002");
        }

        @Test
        void otherIncomeIsRequiredAndNotNegative() {
            assertThat(problem(() -> PitSplitter.split(HOUSING, n("1"), null, null)))
                    .isEqualTo("other-taxable-income-required");
            assertThat(problem(() -> PitSplitter.split(HOUSING, n("1"), null, n("-1"))))
                    .isEqualTo("invalid-other-taxable-income");
        }
    }

    @Nested
    class RefusedInputs {

        @Test
        void negativeAmountIsRefused() {
            assertThat(problem(() -> PitSplitter.split(MEAL, n("-1"), null, null)))
                    .isEqualTo("invalid-pit-split-amount");
            assertThat(problem(() -> PitSplitter.split(new FullyTaxable(), n("-0.0001"), null, null)))
                    .isEqualTo("invalid-pit-split-amount");
        }

        @Test
        void missingOrOverPreciseAmountIsRefused() {
            assertThat(problem(() -> PitSplitter.split(MEAL, null, null, null))).isEqualTo("invalid-pit-split-amount");
            assertThat(problem(() -> PitSplitter.split(MEAL, n("1.00001"), null, null)))
                    .isEqualTo("invalid-pit-split-amount");
            assertThat(problem(() -> PitSplitter.split(MEAL, n("1000000000000000"), null, null)))
                    .isEqualTo("invalid-pit-split-amount");
        }

        @Test
        void negativeUsedInPeriodIsRefused() {
            assertThat(problem(() -> PitSplitter.split(UNIFORM, n("1"), n("-1"), null)))
                    .isEqualTo("invalid-pit-cap-used");
        }
    }

    @Nested
    class CapCombination {

        @Test
        void taxableAndExemptTakeNoCap() {
            assertThat(PitExemptions.of(PitTreatment.TAXABLE, null, null, null, null)).isInstanceOf(FullyTaxable.class);
            assertThat(PitExemptions.of(PitTreatment.EXEMPT, null, null, null, null)).isInstanceOf(FullyExempt.class);
        }

        @Test
        void legalKeyOnly() {
            assertThat(PitExemptions.of(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.MEAL_MONTHLY, n("730000"), null,
                    PitCapPeriod.MONTH)).isEqualTo(new AmountCap(n("730000"), PitCapPeriod.MONTH));
        }

        @Test
        void companyAmountOnly() {
            assertThat(PitExemptions.of(PitTreatment.PARTIAL_EXEMPT, null, null, n("1000000.00"),
                    PitCapPeriod.MONTH)).isEqualTo(new AmountCap(n("1000000"), PitCapPeriod.MONTH));
        }

        @Test
        void bothSetTheLowerWins() {
            assertThat(PitExemptions.of(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.MEAL_MONTHLY, n("730000"),
                    n("500000"), PitCapPeriod.MONTH)).isEqualTo(new AmountCap(n("500000"), PitCapPeriod.MONTH));
            assertThat(PitExemptions.of(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.MEAL_MONTHLY, n("730000"),
                    n("900000"), PitCapPeriod.MONTH)).isEqualTo(new AmountCap(n("730000"), PitCapPeriod.MONTH));
        }

        @Test
        void aLegalCapOfZeroMeansNothingExempt() {
            PitExemption rule = PitExemptions.of(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.MEAL_MONTHLY,
                    BigDecimal.ZERO, null, PitCapPeriod.MONTH);
            parts(PitSplitter.split(rule, n("100"), null, null), "0", "100");
        }

        @Test
        void invalidLegalValuesFailClosed() {
            assertThat(problem(() -> PitExemptions.of(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.MEAL_MONTHLY,
                    n("-1"), null, PitCapPeriod.MONTH))).isEqualTo("legal-parameter-invalid");
            assertThat(problem(() -> PitExemptions.of(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.MEAL_MONTHLY,
                    n("0.00001"), null, PitCapPeriod.MONTH))).isEqualTo("legal-parameter-invalid");
            assertThat(problem(() -> PitExemptions.of(PitTreatment.PARTIAL_EXEMPT,
                    PitCapKeys.HOUSING_TAXABLE_MAX_PCT, n("100.01"), null, PitCapPeriod.MONTH)))
                    .isEqualTo("legal-parameter-invalid");
        }

        @Test
        void missingCapOrPeriodIsRefused() {
            assertThat(problem(() -> PitExemptions.of(PitTreatment.PARTIAL_EXEMPT, null, null, null,
                    PitCapPeriod.MONTH))).isEqualTo("pit-cap-required");
            assertThat(problem(() -> PitExemptions.of(PitTreatment.PARTIAL_EXEMPT, null, null, n("1"), null)))
                    .isEqualTo("pit-cap-period-required");
        }

        @Test
        void anUnresolvedKeyIsAProgrammingError() {
            assertThatThrownBy(() -> PitExemptions.of(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.MEAL_MONTHLY, null,
                    null, PitCapPeriod.MONTH)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void housingIsRecognisedByItsKey() {
            assertThat(PitExemptions.of(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.HOUSING_TAXABLE_MAX_PCT, n("15"),
                    null, PitCapPeriod.MONTH)).isEqualTo(new TaxableShareOfOtherIncome(n("15")));
            assertThat(PitCapKeys.isTaxableShareKey(PitCapKeys.HOUSING_TAXABLE_MAX_PCT)).isTrue();
            assertThat(PitCapKeys.isTaxableShareKey(PitCapKeys.MEAL_MONTHLY)).isFalse();
            assertThat(PitCapKeys.isTaxableShareKey(null)).isFalse();
        }

        @Test
        void housingTakesNoCompanyAmountAndOnlyAMonthlyPeriod() {
            assertThat(problem(() -> PitExemptions.of(PitTreatment.PARTIAL_EXEMPT,
                    PitCapKeys.HOUSING_TAXABLE_MAX_PCT, n("15"), n("1000000"), PitCapPeriod.MONTH)))
                    .isEqualTo("pit-cap-amount-not-applicable");
            assertThat(problem(() -> PitExemptions.of(PitTreatment.PARTIAL_EXEMPT,
                    PitCapKeys.HOUSING_TAXABLE_MAX_PCT, n("15"), null, PitCapPeriod.YEAR)))
                    .isEqualTo("pit-cap-period-not-applicable");
        }
    }

    @Test
    void presetsHaveStableCodesAndStatutoryKeys() {
        assertThat(PitPresets.ALL).extracting(PitPresets.Preset::code).containsExactly("ALW_LUNCH", "ALW_UNIFORM",
                "ALW_HOUSING", "ALW_PHONE", "ALW_FUEL", "ALW_TRAVEL");
        assertThat(PitPresets.byCode("ALW_LUNCH").capKey()).isEqualTo(PitCapKeys.MEAL_MONTHLY);
        assertThat(PitPresets.byCode("ALW_UNIFORM").capPeriod()).isEqualTo(PitCapPeriod.YEAR);
        assertThat(PitPresets.byCode("ALW_PHONE").companyPolicy()).isTrue();
        assertThat(PitPresets.byCode("NOPE")).isNull();
    }
}
