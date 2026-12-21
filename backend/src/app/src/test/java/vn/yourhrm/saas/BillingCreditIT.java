package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * D-dev1-09/14: an overpayment becomes the tenant's credit balance (never a negative invoice line), a manual refund
 * needs a reason, the balance pays the next invoice issued; an upward adjustment is a receivable of its own, a
 * downward adjustment of a paid invoice is credited.
 */
class BillingCreditIT extends BillingTestBase {

    static final String BIL = "/api/v1/platform/billing";

    String issue(UUID tenant, YearMonth month) throws Exception {
        String id = read(opPost(BIL + "/tenants/" + tenant + "/invoices", "{\"day\":\"" + month.atDay(1) + "\"}")
                .andExpect(status().isCreated()), "$.invoice.id");
        opPost(BIL + "/tenants/" + tenant + "/invoices/" + id + "/issue", null).andExpect(status().isOk());
        return id;
    }

    BigDecimal amount(String sql, Object... args) {
        return ADMIN.queryForObject(sql, BigDecimal.class, args);
    }

    @Test
    void anOverpaymentIsCreditedRefundedInPartAndPaysTheNextInvoice() throws Exception {
        String sfx = sfx();
        UUID tenant = tenant(sfx, planVersion(sfx));
        priceBook(sfx, tenant);
        YearMonth m1 = YearMonth.from(today()).minusMonths(2);
        String a = issue(tenant, m1);
        BigDecimal totalA = amount("select total_amount from saas.invoice where id = ?::uuid", a);
        String t = BIL + "/tenants/" + tenant;

        opPost(t + "/invoices/" + a + "/payments", "{\"amount\":" + totalA.add(BigDecimal.valueOf(1_000_000))
                + ",\"reference\":\"UNC-" + sfx + "\"}").andExpect(status().isCreated());
        assertThat(ADMIN.queryForObject("select status || '/' || (paid_amount = total_amount) from saas.invoice "
                + "where id = ?::uuid", String.class, a)).isEqualTo("PAID/true");
        opGet(t + "/credits").andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(1_000_000))
                .andExpect(jsonPath("$.entries[0].entryType").value("CREDIT"))
                .andExpect(jsonPath("$.entries[0].source").value("OVERPAYMENT"));
        assertThat(count("select count(*) from saas.invoice_line where tenant_id = ? and line_amount < 0", tenant))
                .isZero();

        opPost(t + "/credits/refunds", "{\"amount\":100000}").andExpect(status().isUnprocessableEntity());
        opPost(t + "/credits/refunds", "{\"amount\":2000000,\"reason\":\"KH đề nghị\"}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("refund-exceeds-balance"));
        opPost(t + "/credits/refunds", "{\"amount\":100000,\"reason\":\"KH đề nghị hoàn qua UNC\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(900_000));
        assertThat(count("select count(*) from saas.platform_audit_event where tenant_id = ? and action = 'CREDIT_REFUNDED'",
                tenant)).isEqualTo(1);

        // the next invoice is paid from the balance at issue
        String b = issue(tenant, m1.plusMonths(1));
        assertThat(amount("select paid_amount from saas.invoice where id = ?::uuid", b))
                .isEqualByComparingTo("900000");
        asGet(owner(tenant), "/api/v1/saas/billing/credits").andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(0)).andExpect(jsonPath("$.entries[0].entryType").value("APPLIED"));
    }

    @Test
    void anUpwardAdjustmentIsANewReceivableAndADownwardOneOfAPaidInvoiceIsCredited() throws Exception {
        String sfx = sfx();
        UUID tenant = tenant(sfx, planVersion(sfx));
        priceBook(sfx, tenant);
        String a = issue(tenant, YearMonth.from(today()).minusMonths(1));
        String t = BIL + "/tenants/" + tenant;
        BigDecimal totalA = amount("select total_amount from saas.invoice where id = ?::uuid", a);
        opPost(t + "/invoices/" + a + "/payments", "{\"amount\":" + totalA + ",\"reference\":\"UNC-" + sfx + "\"}")
                .andExpect(status().isCreated());

        String up = read(opPost(t + "/invoices/" + a + "/adjustments", """
                {"reason":"Bổ sung 10 NV","lines":[{"itemCode":"hr","description":"Thêm 10 NV","amount":200000}]}""")
                .andExpect(status().isCreated()), "$.invoice.id");
        assertThat(ADMIN.queryForObject("select status || '/' || adjusted_amount::int from saas.invoice where id = ?::uuid",
                String.class, a)).isEqualTo("PAID/0");
        assertThat(ADMIN.queryForObject("select status || '/' || total_amount::int || '/' || (due_date is not null) "
                + "from saas.invoice where id = ?::uuid", String.class, up)).isEqualTo("ISSUED/216000/true");

        // -100k on the paid original: 108k credit, allocated at once to the open adjustment invoice
        opPost(t + "/invoices/" + a + "/adjustments", """
                {"reason":"Giảm 5 NV","lines":[{"itemCode":"hr","description":"Giảm 5 NV","amount":-100000}]}""")
                .andExpect(status().isCreated());
        assertThat(amount("select paid_amount from saas.invoice where id = ?::uuid", up)).isEqualByComparingTo("108000");
        opGet(t + "/credits").andExpect(jsonPath("$.balance").value(0));
        assertThat(count("select count(*) from saas.billing_credit where tenant_id = ? and source = 'ADJUSTMENT' "
                + "and amount = 108000", tenant)).isEqualTo(1);
    }
}
