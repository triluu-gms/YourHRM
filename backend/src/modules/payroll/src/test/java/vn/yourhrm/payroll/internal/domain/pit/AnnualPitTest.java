package vn.yourhrm.payroll.internal.domain.pit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.pit.AnnualPit.Month;
import vn.yourhrm.payroll.internal.domain.pit.AnnualPit.Result;

/** Annual PIT of an authorised employee, 2026 schedule of the BRD (examples, {@code [verify-legal]}). */
class AnnualPitTest {

    static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    static Map<String, Object> bracket(String upTo, String rate) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("upTo", upTo == null ? null : d(upTo));
        b.put("rate", d(rate));
        return b;
    }

    final Map<String, Object> law = new HashMap<>(Map.of(
            PayrollLegalKeys.PIT_BRACKETS, List.of(bracket("10000000", "5"), bracket("30000000", "10"),
                    bracket("60000000", "20"), bracket("100000000", "30"), bracket(null, "35")),
            PayrollLegalKeys.PIT_DEDUCTION_SELF, d("15500000"),
            PayrollLegalKeys.PIT_DEDUCTION_DEPENDANT, d("6200000")));
    final LegalSource legal = (key, asOf) -> Optional.ofNullable(law.get(key));

    static List<Month> months(int from, int to, String taxable, String ins, String withheld) {
        List<Month> out = new ArrayList<>();
        for (int m = from; m <= to; m++) {
            out.add(new Month(LocalDate.of(2026, m, 1), "RUN", d(taxable), d(ins), BigDecimal.ZERO, d(withheld)));
        }
        return out;
    }

    @Test
    void evenIncomeWithheldMonthlyNeedsNoAdjustment() {
        // 30M a month, insurance 3.15M: 11.35M assessable -> 635,000 a month; the year: 136.2M -> 7,620,000
        Result r = AnnualPit.compute(months(1, 12, "30000000", "3150000", "635000"), 12, 0, legal, 2026, null, null);
        assertThat(r.taxable()).isEqualByComparingTo("360000000");
        assertThat(r.selfDeduction()).isEqualByComparingTo("186000000");
        assertThat(r.assessable()).isEqualByComparingTo("136200000");
        assertThat(r.due()).isEqualByComparingTo("7620000");
        assertThat(r.withheld()).isEqualByComparingTo("7620000");
        assertThat(r.refund()).isZero();
        assertThat(r.payable()).isZero();
        assertThat(r.missingMonths()).isEmpty();
    }

    @Test
    void dependantMonthsAndUnevenIncomeGiveARefund() {
        // a dependant for 6 months (late registration counted at finalisation): 37.2M more deduction
        Result r = AnnualPit.compute(months(1, 12, "30000000", "3150000", "635000"), 12, 6, legal, 2026, null, null);
        assertThat(r.dependantDeduction()).isEqualByComparingTo("37200000");
        assertThat(r.due()).isEqualByComparingTo("4950000");
        assertThat(r.refund()).isEqualByComparingTo("2670000");
        assertThat(r.familyDeduction()).isEqualByComparingTo("223200000");

        // 11 months of 20M (225,000 each) and a December of 80M (9,850,000): the year owes 5,700,000
        List<Month> uneven = months(1, 11, "20000000", "0", "225000");
        uneven.add(new Month(LocalDate.of(2026, 12, 1), "RUN", d("80000000"), BigDecimal.ZERO, BigDecimal.ZERO,
                d("9850000")));
        Result u = AnnualPit.compute(uneven, 12, 0, legal, 2026, null, null);
        assertThat(u.due()).isEqualByComparingTo("5700000");
        assertThat(u.withheld()).isEqualByComparingTo("12325000");
        assertThat(u.refund()).isEqualByComparingTo("6625000");
    }

    @Test
    void openingMonthsCountAndMissingMonthsAreListed() {
        // hired 15 March: March .. May from the opening balance (nothing withheld), June .. November from runs
        List<Month> ms = new ArrayList<>();
        for (int m = 3; m <= 5; m++) {
            ms.add(new Month(LocalDate.of(2026, m, 1), "OPENING", d("40000000"), BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO));
        }
        ms.addAll(months(6, 11, "40000000", "0", "1000000"));
        Result r = AnnualPit.compute(ms, 12, 0, legal, 2026, LocalDate.of(2026, 3, 15), null);
        // 360M - 186M = 174M: 120M x 5% + 54M x 10% = 11.4M; withheld 6M -> 5.4M more
        assertThat(r.due()).isEqualByComparingTo("11400000");
        assertThat(r.payable()).isEqualByComparingTo("5400000");
        assertThat(r.refund()).isZero();
        assertThat(r.months()).hasSize(9);
        assertThat(r.missingMonths()).containsExactly(LocalDate.of(2026, 12, 1));

        Result left = AnnualPit.compute(ms, 12, 0, legal, 2026, LocalDate.of(2026, 3, 15),
                LocalDate.of(2026, 11, 30));
        assertThat(left.missingMonths()).isEmpty();
    }

    @Test
    void aMissingLegalValueIsReported() {
        law.remove(PayrollLegalKeys.PIT_BRACKETS);
        assertThatThrownBy(() -> AnnualPit.compute(months(1, 1, "1", "0", "0"), 12, 0, legal, 2026, null, null))
                .isInstanceOf(CalcError.class).extracting("code").isEqualTo("legal-parameter-missing");
    }
}
