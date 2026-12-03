package vn.yourhrm.payroll.internal.domain.pit;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class Pit05QttTest {

    static BigDecimal d(long v) {
        return BigDecimal.valueOf(v);
    }

    static final List<Pit05Qtt.Entry> ENTRIES = List.of(
            // A authorised: refund 650,000
            new Pit05Qtt.Entry("E:a", false, true, true, d(120_000_000), d(650_000), d(0), d(0), d(650_000)),
            // B authorised: extra 1,000,000
            new Pit05Qtt.Entry("E:b", false, true, true, d(300_000_000), d(7_520_000), d(8_520_000), d(1_000_000),
                    d(0)),
            // C did not authorise, nothing withheld
            new Pit05Qtt.Entry("E:c", false, true, false, d(80_000_000), d(0), null, null, null),
            // D non-resident employee, 20%
            new Pit05Qtt.Entry("E:d", true, false, false, d(10_000_000), d(2_000_000), null, null, null),
            // a casual payee, 10%
            new Pit05Qtt.Entry("C:x", false, false, false, d(5_000_000), d(500_000), null, null, null),
            // a casual payee below the threshold
            new Pit05Qtt.Entry("C:y", false, false, false, d(1_500_000), d(0), null, null, null));

    @Test
    void theMainFormIsComputedFromTheAnnexLines() {
        Pit05Qtt.Indicators i = Pit05Qtt.compute(ENTRIES);
        assertThat(i.get("HEADCOUNT_TOTAL")).isEqualByComparingTo("6");
        assertThat(i.get("HEADCOUNT_RESIDENT_CONTRACT")).isEqualByComparingTo("3");
        assertThat(i.get("WITHHELD_TOTAL")).isEqualByComparingTo("4");
        assertThat(i.get("WITHHELD_RESIDENT")).isEqualByComparingTo("3");
        assertThat(i.get("WITHHELD_NON_RESIDENT")).isEqualByComparingTo("1");
        assertThat(i.get("AUTHORISED")).isEqualByComparingTo("2");
        assertThat(i.get("TAXABLE_TOTAL")).isEqualByComparingTo("516500000");
        assertThat(i.get("TAXABLE_RESIDENT_CONTRACT")).isEqualByComparingTo("500000000");
        assertThat(i.get("TAXABLE_NON_RESIDENT")).isEqualByComparingTo("10000000");
        assertThat(i.get("TAXABLE_WITHHELD_RESIDENT")).isEqualByComparingTo("425000000");
        assertThat(i.get("PIT_TOTAL")).isEqualByComparingTo("10670000");
        assertThat(i.get("PIT_RESIDENT_CONTRACT")).isEqualByComparingTo("8170000");
        assertThat(i.get("PIT_AUTHORISED_DUE")).isEqualByComparingTo("8520000");
        assertThat(i.get("PIT_AUTHORISED_PAYABLE")).isEqualByComparingTo("1000000");
        assertThat(i.get("PIT_AUTHORISED_REFUND")).isEqualByComparingTo("650000");
        assertThat(i.values().keySet()).containsExactlyElementsOf(Pit05Qtt.ORDER);
        assertThat(Pit05Qtt.DEFAULT_CODES.get("PIT_AUTHORISED_REFUND")).isEqualTo("ct40");
    }

    @Test
    void theReturnIsReconciledWithTheMonthlyAndQuarterlyReturns() {
        Pit05Qtt.Indicators i = Pit05Qtt.compute(ENTRIES);
        List<Pit05Qtt.KkReturn> kk = List.of(
                new Pit05Qtt.KkReturn(LocalDate.of(2027, 1, 1), 3, "SUBMITTED", d(200_000_000), d(5_000_000)),
                new Pit05Qtt.KkReturn(LocalDate.of(2027, 4, 1), 3, "SUBMITTED", d(316_500_000), d(5_670_000)),
                new Pit05Qtt.KkReturn(LocalDate.of(2027, 7, 1), 3, "EXPORTED", d(0), d(0)),
                new Pit05Qtt.KkReturn(LocalDate.of(2027, 10, 1), 3, "EXPORTED", d(0), d(0)));
        Pit05Qtt.Reconciliation r = Pit05Qtt.reconcile(2027, i, kk);
        assertThat(r.matches()).isTrue();
        assertThat(r.monthsWithoutReturn()).isEmpty();

        Pit05Qtt.Reconciliation gap = Pit05Qtt.reconcile(2027, i, kk.subList(1, 4));
        assertThat(gap.matches()).isFalse();
        assertThat(gap.taxableDifference()).isEqualByComparingTo("200000000");
        assertThat(gap.pitDifference()).isEqualByComparingTo("5000000");
        assertThat(gap.monthsWithoutReturn()).containsExactly(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 2, 1),
                LocalDate.of(2027, 3, 1));
    }
}
