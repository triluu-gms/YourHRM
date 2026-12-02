package vn.yourhrm.payroll.internal.domain.calc;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.amount;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.bracket;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.d;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.flags;
import static vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.has;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ComponentDef;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Prior;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.VariableInput;
import vn.yourhrm.payroll.internal.domain.calc.PayrollKernelTest.Case;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.NonProratedRule;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.component.RoundingRule;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;

/**
 * PIT of the kernel (US-PAY-068..073; BR-PAY-050..054, 060, 081). Legal values are BRD §5 examples
 * {@code [verify-legal]}: the cases check the mechanics (brackets from parameters, month accumulation, family deduction
 * once and on the PIT-primary employment, casual withholding), not the law. January 2027, standard days 21.
 */
class PitKernelTest {

    static final LocalDate JAN = LocalDate.of(2027, 1, 1);

    static CalcInput.Pit pit(Prior prior) {
        return new CalcInput.Pit(JAN, prior, false, false, 1, 1);
    }

    /** The 5-bracket schedule with the 2026 deductions (Luật Thuế TNCN 2025, Nghị quyết 110/2025), [verify-legal]. */
    static Case reform(Case c) {
        c.law.put(PayrollLegalKeys.PIT_BRACKETS, List.of(bracket("10000000", "5"), bracket("30000000", "10"),
                bracket("60000000", "20"), bracket("100000000", "30"), bracket(null, "35")));
        c.law.put(PayrollLegalKeys.PIT_DEDUCTION_SELF, d("15500000"));
        c.law.put(PayrollLegalKeys.PIT_DEDUCTION_DEPENDANT, d("6200000"));
        return c;
    }

    // ------------------------------------------------------------------------------------ US-PAY-068 / 069

    @Test
    void residentProgressiveWithTheSevenBracketSchedule() {
        Case c = new Case().gross("40000000");
        c.dependants = 1;
        CalcResult r = c.run();
        // 40,000,000 - 4,200,000 insurance - 11,000,000 - 4,400,000 = 20,400,000
        // 5,000,000 x 5% + 5,000,000 x 10% + 8,000,000 x 15% + 2,400,000 x 20% = 2,430,000
        assertThat(r.totals().assessable()).isEqualByComparingTo("20400000");
        assertThat(r.totals().pit()).isEqualByComparingTo("2430000");
        CalcResult.Pit p = r.pit();
        assertThat(p.method()).isEqualTo("PROGRESSIVE");
        assertThat(p.residency()).isEqualTo("RESIDENT");
        assertThat(p.taxMonth()).isEqualTo(JAN);
        assertThat(p.familyApplied()).isTrue();
        assertThat(p.selfDeduction()).isEqualByComparingTo("11000000");
        assertThat(p.dependants()).isEqualTo(1);
        assertThat(p.dependantDeduction()).isEqualByComparingTo("4400000");
        assertThat(p.insurance()).isEqualByComparingTo("4200000");
        assertThat(p.taxable()).isEqualByComparingTo("40000000");
        assertThat(p.monthTotal()).isEqualByComparingTo("2430000");
        assertThat(p.alreadyWithheld()).isZero();
        assertThat(p.amount()).isEqualByComparingTo("2430000");
    }

    @Test
    void residentProgressiveWithTheFiveBracketScheduleAndTheNewDeductions() {
        Case c = reform(new Case().gross("40000000"));
        c.dependants = 1;
        CalcResult r = c.run();
        // 40,000,000 - 4,200,000 - 15,500,000 - 6,200,000 = 14,100,000: 10,000,000 x 5% + 4,100,000 x 10%
        assertThat(r.totals().assessable()).isEqualByComparingTo("14100000");
        assertThat(r.totals().pit()).isEqualByComparingTo("910000");
        assertThat(r.totals().familyDeduction()).isEqualByComparingTo("21700000");
    }

    @Test
    void theTopBracketIsOpenEnded() {
        Case c = reform(new Case().gross("200000000"));
        c.insured = Set.of();
        CalcResult r = c.run();
        // 184,500,000: 500,000 + 2,000,000 + 6,000,000 + 12,000,000 + 84,500,000 x 35% = 50,075,000
        assertThat(r.totals().assessable()).isEqualByComparingTo("184500000");
        assertThat(r.totals().pit()).isEqualByComparingTo("50075000");
    }

    @Test
    void noTaxBelowTheDeductions() {
        Case c = new Case().gross("10000000");
        CalcResult r = c.run();
        assertThat(r.totals().assessable()).isZero();
        assertThat(r.totals().pit()).isZero();
        assertThat(r.pit().amount()).isZero();
    }

    // ------------------------------------------------------------------------------------------ US-PAY-070

    @Test
    void aSecondRunOfTheMonthIsTaxedOnTheMonthCumulativeIncome() {
        Case c = new Case().gross("20000000");
        // an earlier run of January paid 10,000,000 taxable, no insurance, withheld 100,000
        c.pit = pit(new Prior(d("10000000"), BigDecimal.ZERO, BigDecimal.ZERO, d("100000"), 1));
        CalcResult r = c.run();
        // month: 30,000,000 - 2,100,000 - 11,000,000 (once) = 16,900,000 -> 250,000 + 500,000 + 6,900,000 x 15%
        CalcResult.Pit p = r.pit();
        assertThat(p.assessable()).isEqualByComparingTo("16900000");
        assertThat(p.monthTotal()).isEqualByComparingTo("1785000");
        assertThat(p.alreadyWithheld()).isEqualByComparingTo("100000");
        assertThat(p.amount()).isEqualByComparingTo("1685000");
        assertThat(p.selfDeduction()).isEqualByComparingTo("11000000");
        assertThat(r.totals().pit()).isEqualByComparingTo("1685000");
        assertThat(r.totals().net()).isEqualByComparingTo(d("20000000").subtract(d("2100000"))
                .subtract(d("1685000")));
        assertThat(r.exceptions()).isEmpty();
    }

    @Test
    void theDeductionIsNotTakenTwiceAcrossRuns() {
        // one run of 20,000,000 or two runs of 10,000,000 in the month: the same tax for the month
        CalcResult whole = new Case().gross("20000000").run();
        Case second = new Case().gross("10000000");
        second.insured = Set.of();
        Case firstHalf = new Case().gross("10000000");
        firstHalf.insured = Set.of();
        CalcResult first = firstHalf.run();
        second.pit = pit(new Prior(first.pit().taxable(), first.pit().insurance(), BigDecimal.ZERO,
                first.pit().amount(), 1));
        CalcResult r = second.run();
        Case one = new Case().gross("20000000");
        one.insured = Set.of();
        CalcResult single = one.run();
        assertThat(first.pit().amount().add(r.pit().amount())).isEqualByComparingTo(single.pit().amount());
        assertThat(whole.pit().amount()).isPositive();
    }

    @Test
    void anOverWithheldMonthIsRefundedWithAWarning() {
        Case c = new Case().gross("15000000");
        c.pit = pit(new Prior(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, d("300000"), 1));
        CalcResult r = c.run();
        // 15,000,000 - 1,575,000 - 11,000,000 = 2,425,000 -> 121,250 due; 300,000 already withheld
        assertThat(r.pit().monthTotal()).isEqualByComparingTo("121250");
        assertThat(r.pit().amount()).isEqualByComparingTo("-178750");
        assertThat(has(r, "pit-over-withheld")).isTrue();
    }

    // ------------------------------------------------------------------------------------------ US-PAY-071

    @Test
    void nonResidentsAreTaxedFlatOnTheMonthsTaxableIncomeWithoutDeductions() {
        Case c = new Case().gross("30000000");
        c.residency = "NON_RESIDENT";
        c.dependants = 2;
        c.pit = pit(new Prior(d("10000000"), BigDecimal.ZERO, BigDecimal.ZERO, d("2000000"), 1));
        CalcResult r = c.run();
        CalcResult.Pit p = r.pit();
        assertThat(p.residency()).isEqualTo("NON_RESIDENT");
        assertThat(p.method()).isEqualTo("FLAT_20");
        assertThat(p.familyApplied()).isFalse();
        assertThat(p.dependants()).isZero();
        assertThat(p.selfDeduction()).isZero();
        assertThat(p.assessable()).isEqualByComparingTo("40000000");
        assertThat(p.monthTotal()).isEqualByComparingTo("8000000");
        assertThat(p.amount()).isEqualByComparingTo("6000000");
    }

    // ------------------------------------------------------------------------------------------ US-PAY-072

    @Test
    void aSecondaryEmploymentIsProgressiveWithoutTheFamilyDeduction() {
        Case c = new Case().gross("20000000");
        c.family = false;
        c.dependants = 1;
        c.pit = new CalcInput.Pit(JAN, Prior.NONE, false, false, 2, 1);
        CalcResult r = c.run();
        // 20,000,000 - 2,100,000 = 17,900,000 -> 250,000 + 500,000 + 7,900,000 x 15% = 1,935,000
        assertThat(r.pit().familyApplied()).isFalse();
        assertThat(r.pit().dependants()).isZero();
        assertThat(r.pit().assessable()).isEqualByComparingTo("17900000");
        assertThat(r.pit().amount()).isEqualByComparingTo("1935000");
        assertThat(r.exceptions()).isEmpty();
    }

    @Test
    void noOrTwoPitPrimaryEmploymentsAreExceptions() {
        Case none = new Case().gross("20000000");
        none.family = false;
        none.pit = new CalcInput.Pit(JAN, Prior.NONE, false, false, 2, 0);
        CalcResult r = none.run();
        assertThat(r.exceptions()).extracting(CalcResult.Exception::code, CalcResult.Exception::severity)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("pit-primary-missing", "WARNING"));

        Case two = new Case().gross("20000000");
        two.pit = new CalcInput.Pit(JAN, Prior.NONE, false, false, 2, 2);
        CalcResult r2 = two.run();
        assertThat(r2.exceptions()).extracting(CalcResult.Exception::code, CalcResult.Exception::severity)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("pit-primary-duplicate", "ERROR"));
    }

    @Test
    void aContractUnderThreeMonthsIsWithheldAtTheCasualRateFromTheThreshold() {
        Case c = new Case().gross("6000000");
        c.insured = Set.of();
        c.pit = new CalcInput.Pit(JAN, Prior.NONE, true, false, 1, 1);
        CalcResult r = c.run();
        assertThat(r.pit().method()).isEqualTo("FLAT_10");
        assertThat(r.pit().familyApplied()).isFalse();
        assertThat(r.pit().amount()).isEqualByComparingTo("600000");

        // with a valid 08/CK-TNCN: nothing withheld
        Case committed = new Case().gross("6000000");
        committed.insured = Set.of();
        committed.pit = new CalcInput.Pit(JAN, Prior.NONE, true, true, 1, 1);
        CalcResult rc = committed.run();
        assertThat(rc.pit().method()).isEqualTo("NONE");
        assertThat(rc.pit().basis()).isEqualTo("COMMITMENT");
        assertThat(rc.pit().amount()).isZero();

        // a payment under the threshold: nothing withheld
        Case small = new Case().gross("6000000");
        small.insured = Set.of();
        small.hire = LocalDate.of(2027, 1, 25); // 5 of 21 days: 1,428,571
        small.pit = new CalcInput.Pit(JAN, Prior.NONE, true, false, 1, 1);
        CalcResult rs = small.run();
        assertThat(rs.pit().method()).isEqualTo("NONE");
        assertThat(rs.pit().basis()).isEqualTo("BELOW_THRESHOLD");
    }

    @Test
    void theProfileOverrideWins() {
        Case c = new Case().gross("20000000");
        c.pitMethod = "FLAT_10";
        CalcResult r = c.run();
        assertThat(r.pit().method()).isEqualTo("FLAT_10");
        assertThat(r.pit().basis()).isEqualTo("OVERRIDE");
        assertThat(r.pit().amount()).isEqualByComparingTo("2000000");
    }

    // ------------------------------------------------------------------------------------------ BR-PAY-050

    static ComponentDef deduction(String code, TreatmentFlags.Pit pit) {
        return new ComponentDef(code, code, ComponentType.DEDUCTION, CalcMethod.MANUAL, null, null,
                flags(false, NonProratedRule.FULL, false, false, pit), RoundingRule.DEFAULT, 90, false, false);
    }

    @Test
    void voluntaryPensionWithinItsCapAndCharityReduceTheAssessableIncome() {
        Case c = new Case().gross("20000000");
        c.component(deduction("PENSION_VOL", new TreatmentFlags.Pit(PitTreatment.PARTIAL_EXEMPT, null,
                d("1000000"), PitCapPeriod.MONTH)));
        c.component(deduction("CHARITY", new TreatmentFlags.Pit(PitTreatment.EXEMPT, null, null, null)));
        c.component(deduction("CANTEEN", PayrollKernelTest.TAXABLE));
        c.inputs.add(new VariableInput("PENSION_VOL", d("1500000"), null));
        c.inputs.add(new VariableInput("CHARITY", d("500000"), null));
        c.inputs.add(new VariableInput("CANTEEN", d("300000"), null));
        CalcResult r = c.run();
        // 6,900,000 - 1,000,000 - 500,000 = 5,400,000 -> 250,000 + 400,000 x 10% = 290,000
        assertThat(r.pit().otherDeductions()).isEqualByComparingTo("1500000");
        assertThat(r.totals().assessable()).isEqualByComparingTo("5400000");
        assertThat(r.totals().pit()).isEqualByComparingTo("290000");
        assertThat(r.totals().deductions()).isEqualByComparingTo("2300000");
        assertThat(amount(r, KernelCodes.NET_PAY)).isEqualByComparingTo(d("20000000").subtract(d("2100000"))
                .subtract(d("290000")).subtract(d("2300000")));

        // an earlier run of the month already used 600,000 of the pension cap
        Case later = new Case().gross("20000000");
        later.component(deduction("PENSION_VOL", new TreatmentFlags.Pit(PitTreatment.PARTIAL_EXEMPT, null,
                d("1000000"), PitCapPeriod.MONTH)));
        later.inputs.add(new VariableInput("PENSION_VOL", d("1500000"), null));
        later.pit = pit(new Prior(BigDecimal.ZERO, BigDecimal.ZERO, d("600000"), BigDecimal.ZERO, 1));
        assertThat(later.run().pit().otherDeductions()).isEqualByComparingTo("400000");
    }

    // ------------------------------------------------------------------------------------------ BR-PAY-062

    @Test
    void theNetPackagesPitIsBorneByTheEmployer() {
        Case c = new Case().net("20000000");
        CalcResult r = c.run();
        assertThat(r.pit().borneByEmployer()).isPositive();
        assertThat(r.pit().borneByEmployer()).isEqualByComparingTo(r.grossedUp().employerPit());
        assertThat(r.pit().amount()).isEqualByComparingTo(r.totals().pit());
    }
}
