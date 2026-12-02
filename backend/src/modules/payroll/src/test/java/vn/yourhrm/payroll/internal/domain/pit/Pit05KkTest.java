package vn.yourhrm.payroll.internal.domain.pit;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.pit.Pit05Kk.Entry;
import vn.yourhrm.payroll.internal.domain.pit.Pit05Kk.Indicators;

class Pit05KkTest {

    private static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    @Test
    void indicatorsByResidencyWithEachIndividualCountedOnce() {
        Indicators i = Pit05Kk.compute(List.of(
                // resident employee, two runs in the period: counted once, withheld
                new Entry("P:a", false, true, d("20000000"), d("500000")),
                new Entry("P:a", false, true, d("5000000"), d("250000")),
                // resident employee below the tax: paid, not withheld
                new Entry("P:b", false, true, d("9000000"), d("0")),
                // non-resident employee, 20%
                new Entry("P:c", true, false, d("30000000"), d("6000000")),
                // casual resident 10%, casual non-resident 20%
                new Entry("C:x", false, false, d("5000000"), d("500000")),
                new Entry("C:y", true, false, d("1000000"), d("200000")),
                // an employee with nothing taxable is not counted
                new Entry("P:z", false, true, d("0"), d("0"))));
        assertThat(i.get("HEADCOUNT_TOTAL")).isEqualByComparingTo("5");
        assertThat(i.get("HEADCOUNT_RESIDENT_CONTRACT")).isEqualByComparingTo("2");
        assertThat(i.get("WITHHELD_RESIDENT")).isEqualByComparingTo("2");
        assertThat(i.get("WITHHELD_NON_RESIDENT")).isEqualByComparingTo("2");
        assertThat(i.get("WITHHELD_TOTAL")).isEqualByComparingTo("4");
        assertThat(i.get("TAXABLE_RESIDENT")).isEqualByComparingTo("39000000");
        assertThat(i.get("TAXABLE_NON_RESIDENT")).isEqualByComparingTo("31000000");
        assertThat(i.get("TAXABLE_TOTAL")).isEqualByComparingTo("70000000");
        assertThat(i.get("TAXABLE_INSURANCE")).isEqualByComparingTo("0");
        assertThat(i.get("TAXABLE_WITHHELD_RESIDENT")).isEqualByComparingTo("30000000");
        assertThat(i.get("TAXABLE_WITHHELD_TOTAL")).isEqualByComparingTo("61000000");
        assertThat(i.get("PIT_RESIDENT")).isEqualByComparingTo("1250000");
        assertThat(i.get("PIT_NON_RESIDENT")).isEqualByComparingTo("6200000");
        assertThat(i.get("PIT_TOTAL")).isEqualByComparingTo("7450000");
        assertThat(i.values().keySet()).containsExactlyElementsOf(Pit05Kk.ORDER);
        assertThat(Pit05Kk.DEFAULT_CODES.get("HEADCOUNT_TOTAL")).isEqualTo("ct21");
        assertThat(Pit05Kk.DEFAULT_CODES.get("PIT_INSURANCE")).isEqualTo("ct36");
    }

    @Test
    void anEmptyPeriodIsAllZero() {
        Indicators i = Pit05Kk.compute(List.of());
        assertThat(i.values().values()).allSatisfy(v -> assertThat(v).isZero());
    }
}
