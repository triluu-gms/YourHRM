package vn.yourhrm.payroll.internal.domain.bankfile;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.bankfile.PaymentPlanner.Account;
import vn.yourhrm.payroll.internal.domain.bankfile.PaymentPlanner.Payee;
import vn.yourhrm.payroll.internal.domain.bankfile.PaymentPlanner.Plan;

class PaymentPlannerTest {

    static Payee payee(String no, String net, Account... accounts) {
        return new Payee(UUID.randomUUID(), UUID.nameUUIDFromBytes(no.getBytes()), UUID.randomUUID(), no,
                "Nhân viên " + no, new BigDecimal(net), List.of(accounts));
    }

    static Account remainder(String bank, String no) {
        return new Account(bank, null, no, null, "VND", "REMAINDER");
    }

    @Test
    void splitsSameBankAndInterbankAndReportsPayeesWithoutAccount() {
        Plan plan = PaymentPlanner.plan(List.of(
                payee("NV03", "600000000", remainder("tcb", "1903000000003")),
                payee("NV01", "18450000", remainder("VCB", " 0071000123456 ")),
                payee("NV02", "9720500", remainder("TCB", "1903000000002")),
                payee("NV04", "5000000", new Account("VCB", null, "0071000999", null, "VND", "PERCENT")),
                payee("NV05", "0", remainder("VCB", "0071000555")),
                payee("NV06", "1000000", new Account("VCB", null, "0071000666", null, "USD", "REMAINDER"))),
                "VCB", "VND", new BigDecimal("500000000"));

        assertThat(plan.lines()).extracting(PaymentPlanner.Planned::employeeNo)
                .containsExactly("NV01", "NV02", "NV03");
        assertThat(plan.lines()).extracting(PaymentPlanner.Planned::transferType)
                .containsExactly("SAME_BANK", "NAPAS", "CITAD");
        assertThat(plan.lines().getFirst().accountNo()).isEqualTo("0071000123456");
        assertThat(plan.lines().getFirst().payeeName()).isEqualTo("Nhân viên NV01");
        assertThat(plan.scope(PaymentPlanner.SAME_BANK)).hasSize(1);
        assertThat(plan.scope(PaymentPlanner.INTERBANK)).hasSize(2);
        assertThat(plan.scope(PaymentPlanner.BOTH)).hasSize(3);
        assertThat(plan.missing()).extracting(PaymentPlanner.Missing::reason).containsExactly("NO_ACCOUNT",
                "CURRENCY");
        assertThat(plan.skipped()).isEqualTo(1);
        assertThat(plan.lines().getFirst().toString()).doesNotContain("0071000123456").contains("****3456");
    }

    @Test
    void withoutACitadThresholdEveryInterbankTransferIsNapas() {
        Plan plan = PaymentPlanner.plan(List.of(payee("NV01", "900000000", remainder("BIDV", "123456789"))), "VCB",
                "VND", null);
        assertThat(plan.lines().getFirst().transferType()).isEqualTo("NAPAS");
    }

    // ------------------------------------------------------------------ BR-PAY-111 (Dev4 pay-p2)

    static Payee payee(String no, String net, PaymentPlanner.Cash cash, Account... accounts) {
        return new Payee(UUID.randomUUID(), UUID.nameUUIDFromBytes(no.getBytes()), UUID.randomUUID(), no,
                "Nhân viên " + no, new BigDecimal(net), List.of(accounts), cash);
    }

    @Test
    void splitAccountsTakeTheirShareInPriorityOrderAndTheRemainderTheRest() {
        Plan plan = PaymentPlanner.plan(List.of(payee("NV01", "18450001", (PaymentPlanner.Cash) null,
                new Account("TCB", null, "1903000222", null, "VND", "PERCENT", new BigDecimal("30")),
                new Account("VCB", null, "0071000333", null, "VND", "REMAINDER", null))), "VCB", "VND", null);
        // 30% of 18,450,001 = 5,535,000 (rounded down); the remainder 12,915,001
        assertThat(plan.lines()).extracting(l -> l.amount().toPlainString())
                .containsExactly("5535000", "12915001");
        assertThat(plan.lines()).extracting(PaymentPlanner.Planned::transferType)
                .containsExactly("NAPAS", "SAME_BANK");
        assertThat(plan.lines().stream().map(PaymentPlanner.Planned::amount).reduce(BigDecimal.ZERO,
                BigDecimal::add)).isEqualByComparingTo("18450001");
    }

    /** BR-PAY-111, decision PAY-P2-25: more than 2 accounts are not split; Payroll does not choose. */
    @Test
    void moreThanTwoAccountsAreReportedAndNotPaid() {
        Plan plan = PaymentPlanner.plan(List.of(payee("NV01", "18450001", new PaymentPlanner.Cash("FIXED",
                        new BigDecimal("1000000")),
                new Account("VCB", null, "0071000111", null, "VND", "FIXED", new BigDecimal("5000000")),
                new Account("TCB", null, "1903000222", null, "VND", "PERCENT", new BigDecimal("30")),
                new Account("VCB", null, "0071000333", null, "VND", "REMAINDER", null))), "VCB", "VND", null);
        assertThat(plan.lines()).isEmpty();
        assertThat(plan.cash()).isEmpty();
        assertThat(plan.missing()).extracting(PaymentPlanner.Missing::reason).containsExactly("TOO_MANY_ACCOUNTS");
    }

    @Test
    void aFixedSplitNeverExceedsTheNetAndCashIsPaidOutsideTheFile() {
        Plan plan = PaymentPlanner.plan(List.of(
                payee("NV01", "3000000", (PaymentPlanner.Cash) null,
                        new Account("VCB", null, "0071000111", null, "VND", "FIXED", new BigDecimal("5000000")),
                        remainder("VCB", "0071000333")),
                payee("NV02", "10000000", new PaymentPlanner.Cash("PERCENT", new BigDecimal("25")),
                        remainder("VCB", "0071000444")),
                payee("NV03", "7000000", new PaymentPlanner.Cash("ALL", null)),
                payee("NV04", "9000000", new PaymentPlanner.Cash("FIXED", new BigDecimal("2000000")))),
                "VCB", "VND", null);
        assertThat(plan.lines()).extracting(PaymentPlanner.Planned::employeeNo, l -> l.amount().toPlainString())
                .containsExactly(org.assertj.core.groups.Tuple.tuple("NV01", "3000000"),
                        org.assertj.core.groups.Tuple.tuple("NV02", "7500000"));
        assertThat(plan.cash()).extracting(PaymentPlanner.CashLine::employeeNo, c -> c.amount().toPlainString())
                .containsExactly(org.assertj.core.groups.Tuple.tuple("NV02", "2500000"),
                        org.assertj.core.groups.Tuple.tuple("NV03", "7000000"));
        // NV04: a cash part but no account for the rest: reported, nothing paid
        assertThat(plan.missing()).extracting(PaymentPlanner.Missing::employeeNo).containsExactly("NV04");
    }
}
