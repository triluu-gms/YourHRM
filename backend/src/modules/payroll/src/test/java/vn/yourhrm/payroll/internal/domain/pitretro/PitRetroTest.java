package vn.yourhrm.payroll.internal.domain.pitretro;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Adjustment;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;

/**
 * Retro pay taxed in its origin month (BR-PAY-064, ORIGIN_MONTH). Legal values are BRD §5 examples
 * {@code [verify-legal]}: the 7-bracket schedule, self deduction 11,000,000, non-resident 20%.
 */
class PitRetroTest {

    static final LocalDate MAR = LocalDate.of(2027, 3, 1);
    static final LocalDate MAR31 = LocalDate.of(2027, 3, 31);

    static Map<String, Object> bracket(String upTo, String rate) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("upTo", upTo == null ? null : new BigDecimal(upTo));
        b.put("rate", new BigDecimal(rate));
        return b;
    }

    static LegalSource law() {
        Map<String, Object> m = new HashMap<>();
        m.put(PayrollLegalKeys.PIT_BRACKETS, List.of(bracket("5000000", "5"), bracket("10000000", "10"),
                bracket("18000000", "15"), bracket("32000000", "20"), bracket("52000000", "25"),
                bracket("80000000", "30"), bracket(null, "35")));
        m.put(PayrollLegalKeys.PIT_DEDUCTION_SELF, new BigDecimal("11000000"));
        m.put(PayrollLegalKeys.PIT_DEDUCTION_DEPENDANT, new BigDecimal("4400000"));
        m.put(PayrollLegalKeys.PIT_NON_RESIDENT_RATE, new BigDecimal("20"));
        return (key, asOf) -> Optional.ofNullable(m.get(key));
    }

    static List<Adjustment> retro() {
        return List.of(
                new Adjustment("BASE_SALARY", "Lương", "EARNING", "RETRO:2027-03", MAR, MAR31,
                        new BigDecimal("2000000"), null, null),
                new Adjustment("SI_EE", "BHXH", "EMPLOYEE_CONTRIBUTION", "RETRO:2027-03", MAR, MAR31,
                        new BigDecimal("160000"), null, null));
    }

    @Test
    void residentDifferenceIsTheOriginMonthsMarginalTax() {
        PitRetro.Base base = new PitRetro.Base(true, true, 0, new BigDecimal("20000000"), new BigDecimal("2100000"),
                BigDecimal.ZERO);
        PitRetro.Result r = PitRetro.recalculate(retro(), base, law(), MAR, MAR, MAR31);
        // before: 20,000,000 - 2,100,000 - 11,000,000 = 6,900,000 -> 250,000 + 190,000 = 440,000
        // after:  8,900,000 -> 250,000 + 390,000 = 640,000
        assertThat(r.taxableDelta()).isEqualByComparingTo("2000000");
        assertThat(r.originalTax()).isEqualByComparingTo("440000");
        assertThat(r.recalculatedTax()).isEqualByComparingTo("640000");
        assertThat(r.taxDelta()).isEqualByComparingTo("200000");
        assertThat(r.adjustments()).hasSize(4);
        Adjustment offset = r.adjustments().get(2);
        assertThat(offset.code()).isEqualTo(PitRetro.BASE_OFFSET);
        assertThat(offset.amount()).isEqualByComparingTo("0");
        assertThat(offset.taxable()).isEqualByComparingTo("-2000000");
        Adjustment pit = r.adjustments().get(3);
        assertThat(pit.code()).isEqualTo(PitRetro.PIT_RETRO);
        assertThat(pit.kind()).isEqualTo("DEDUCTION");
        assertThat(pit.amount()).isEqualByComparingTo("200000");
        assertThat(pit.detail()).isEqualTo("RETRO:2027-03");
    }

    @Test
    void aNegativeRetroIsRefunded() {
        PitRetro.Base base = new PitRetro.Base(true, true, 0, new BigDecimal("20000000"), new BigDecimal("2100000"),
                BigDecimal.ZERO);
        List<Adjustment> cut = List.of(new Adjustment("BASE_SALARY", "Lương", "EARNING", "RETRO:2027-03", MAR,
                MAR31, new BigDecimal("-2000000"), null, null));
        PitRetro.Result r = PitRetro.recalculate(cut, base, law(), MAR, MAR, MAR31);
        // 4,900,000 -> 245,000; refund 195,000
        assertThat(r.taxDelta()).isEqualByComparingTo("-195000");
        assertThat(r.adjustments().getLast().amount()).isEqualByComparingTo("-195000");
    }

    @Test
    void nonResidentIsTheFlatRateOnTheDelta() {
        PitRetro.Base base = new PitRetro.Base(false, false, 0, new BigDecimal("30000000"), BigDecimal.ZERO,
                BigDecimal.ZERO);
        PitRetro.Result r = PitRetro.recalculate(retro(), base, law(), MAR, MAR, MAR31);
        assertThat(r.taxDelta()).isEqualByComparingTo("400000");
    }

    @Test
    void contributionsOnlyChangeNothing() {
        PitRetro.Base base = new PitRetro.Base(true, true, 0, new BigDecimal("20000000"), BigDecimal.ZERO,
                BigDecimal.ZERO);
        List<Adjustment> only = List.of(retro().get(1));
        PitRetro.Result r = PitRetro.recalculate(only, base, law(), MAR, MAR, MAR31);
        assertThat(r.taxDelta()).isZero();
        assertThat(r.adjustments()).containsExactlyElementsOf(only);
    }

    @Test
    void missingOriginMonthLawFails() {
        PitRetro.Base base = new PitRetro.Base(true, true, 0, new BigDecimal("20000000"), BigDecimal.ZERO,
                BigDecimal.ZERO);
        assertThatThrownBy(() -> PitRetro.recalculate(retro(), base, (k, d) -> Optional.empty(), MAR, MAR, MAR31))
                .isInstanceOf(CalcError.class);
    }
}
