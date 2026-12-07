package vn.yourhrm.payroll.internal.domain.settlement;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Adjustment;
import vn.yourhrm.payroll.internal.domain.settlement.SettlementItems.Item;

/** US-PAY-087 (decision P14-04): the computed items of a final settlement. */
class SettlementItemsTest {

    static final BigDecimal BASE = new BigDecimal("26000000");
    static final BigDecimal STD = new BigDecimal("26");

    @Test
    void leavePayoutAndNoticeCompensationAtTheDailyRate() {
        List<Item> items = SettlementItems.computed(BASE, STD, new BigDecimal("2.5"), BigDecimal.ZERO, "EMPLOYER",
                3, null);
        assertThat(items).extracting(Item::code).containsExactly("LEAVE_PAYOUT", "NOTICE_PAY");
        assertThat(items.get(0).amount()).isEqualByComparingTo("2500000");
        assertThat(items.get(0).kind()).isEqualTo("EARNING");
        assertThat(items.get(1).amount()).isEqualByComparingTo("3000000");
    }

    @Test
    void anEmployeeShortOfNoticePaysAPenaltyAndAdvanceLeaveIsRecovered() {
        List<Item> items = SettlementItems.computed(BASE, STD, BigDecimal.ZERO, new BigDecimal("1"), "EMPLOYEE", 2,
                null);
        assertThat(items).extracting(Item::code, Item::kind).containsExactly(
                org.assertj.core.groups.Tuple.tuple("LEAVE_RECOVERY", "DEDUCTION"),
                org.assertj.core.groups.Tuple.tuple("NOTICE_PENALTY", "DEDUCTION"));
        assertThat(items.get(1).amount()).isEqualByComparingTo("2000000");
    }

    @Test
    void severanceIsNotTaxableAndEveryItemIsAnAdjustment() {
        List<Item> items = SettlementItems.computed(BASE, STD, null, null, "MUTUAL", 5, new BigDecimal("13000000"));
        assertThat(items).extracting(Item::code).containsExactly("SEVERANCE_PAY");
        List<Adjustment> adj = SettlementItems.adjustments(items, LocalDate.of(2027, 2, 1),
                LocalDate.of(2027, 2, 28));
        assertThat(adj).singleElement().satisfies(a -> {
            assertThat(a.detail()).isEqualTo("SETTLEMENT:SEVERANCE");
            assertThat(a.taxable()).isEqualByComparingTo("0");
            assertThat(a.amount()).isEqualByComparingTo("13000000");
        });
        assertThat(SettlementItems.computed(null, STD, BigDecimal.ONE, null, null, null, null).getFirst().amount())
                .isEqualByComparingTo("0");
    }

    @Test
    void onlyTheStatutorySeveranceIsExemptWhatIsPaidAboveIsTaxable() {
        Item above = SettlementItems.severance("SEVERANCE", new BigDecimal("40000000"), new BigDecimal("100000000"));
        assertThat(above.code()).isEqualTo("SEVERANCE_PAY");
        assertThat(above.amount()).isEqualByComparingTo("100000000");
        assertThat(above.taxable()).isEqualByComparingTo("60000000");
        Item statutory = SettlementItems.severance("JOB_LOSS", new BigDecimal("40000000"), new BigDecimal("40000000"));
        assertThat(statutory.code()).isEqualTo("JOB_LOSS_PAY");
        assertThat(statutory.taxable()).isEqualTo(BigDecimal.ZERO);
    }
}
