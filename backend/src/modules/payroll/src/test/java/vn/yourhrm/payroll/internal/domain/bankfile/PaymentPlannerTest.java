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
}
