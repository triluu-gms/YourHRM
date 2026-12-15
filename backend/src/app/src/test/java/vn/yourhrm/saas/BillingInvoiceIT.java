package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.saas.internal.infra.billing.DevEInvoiceProvider;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-SAAS-014/015: a monthly invoice is drafted from the price book, committed seats vs month-end billable headcount,
 * issued as an e-invoice through the provider stub (a refusal keeps the draft), becomes immutable and freezes the
 * month's usage; corrections are ADJUSTMENT and REPLACEMENT invoices naming the original; the Tenant Owner sees the
 * issued invoices only.
 */
class BillingInvoiceIT extends BillingTestBase {

    static final String BIL = "/api/v1/platform/billing";

    @Autowired
    DevEInvoiceProvider einvoice;

    /** A published book: core FLAT 500k, hr PEPM 20k, VAT 8 %, set on the tenant's subscription. */
    protected String priceBook(String sfx, UUID tenant) throws Exception {
        String bookId = read(opPost("/api/v1/platform/billing/catalogue/price-books", """
                {"code":"INV-%s","name":"Bảng giá hóa đơn","vatCategory":"RATE","vatRate":0.08,
                 "quarterlyDiscountRate":0.05,"validFrom":"2020-01-01","isDefault":false}""".formatted(sfx))
                .andExpect(status().isCreated()), "$.book.id");
        opPost("/api/v1/platform/billing/catalogue/price-books/" + bookId + "/entries",
                "{\"itemCode\":\"core\",\"pricingModel\":\"FLAT\",\"unitPrice\":500000}").andExpect(status().isOk());
        opPost("/api/v1/platform/billing/catalogue/price-books/" + bookId + "/entries",
                "{\"itemCode\":\"hr\",\"pricingModel\":\"PEPM\",\"unitPrice\":20000}").andExpect(status().isOk());
        opPost("/api/v1/platform/billing/catalogue/price-books/" + bookId + "/publish", null)
                .andExpect(status().isOk());
        ADMIN.update("update saas.subscription set price_book_id = ?::uuid where tenant_id = ?", bookId, tenant);
        return bookId;
    }

    protected void billable(UUID tenant, YearMonth month, String module, int quantity, String source) {
        UUID le = ADMIN.queryForObject("select id from core.legal_entity where tenant_id = ? limit 1", UUID.class,
                tenant);
        ADMIN.update("""
                insert into saas.usage_record (tenant_id, usage_month, measured_on, metric_code, module_code,
                       legal_entity_id, quantity, source)
                values (?, ?, ?, 'BILLABLE_PERSON', ?, ?, ?, ?)""", tenant, month.atDay(1), month.atEndOfMonth(),
                module, le, quantity, source);
    }

    static BigDecimal num(ResultActions r, String path) throws Exception {
        return new BigDecimal(read(r, path));
    }

    @Test
    void aMonthIsDraftedIssuedFrozenAndCorrectedByAdjustmentAndReplacement() throws Exception {
        String sfx = sfx();
        UUID tenant = tenant(sfx, planVersion(sfx));
        priceBook(sfx, tenant);
        YearMonth month = YearMonth.now().minusMonths(1);
        billable(tenant, month, "hr", 37, "SNAPSHOT_JOB");
        billable(tenant, month, "pay", 60, "SNAPSHOT_JOB");
        String t = BIL + "/tenants/" + tenant;

        // draft: core 500k + hr max(50 committed, 37) x 20k + pay max(50, 60) x 30k (contract price) = 3.3M + 8 % VAT
        ResultActions draft = opPost(t + "/invoices", "{\"day\":\"" + month.atDay(15) + "\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.invoice.status").value("DRAFT"))
                .andExpect(jsonPath("$.invoice.kind").value("ORIGINAL"))
                .andExpect(jsonPath("$.invoice.buyerTaxCode").value("0301234567"))
                .andExpect(jsonPath("$.lines.length()").value(3));
        assertThat(num(draft, "$.invoice.subtotal")).isEqualByComparingTo("3300000");
        assertThat(num(draft, "$.invoice.vat")).isEqualByComparingTo("264000");
        assertThat(num(draft, "$.invoice.total")).isEqualByComparingTo("3564000");
        // re-generating replaces the draft
        String id = read(opPost(t + "/invoices", "{\"day\":\"" + month.atDay(1) + "\"}")
                .andExpect(status().isCreated()), "$.invoice.id");
        assertThat(count("select count(*) from saas.invoice where tenant_id = ?", tenant)).isEqualTo(1);

        // contract terms: 30 days
        opPut(t + "/profile", "{\"paymentTermsDays\":30}").andExpect(status().isOk())
                .andExpect(jsonPath("$.effectivePaymentTermsDays").value(30))
                .andExpect(jsonPath("$.effectiveDunningSteps.length()").value(4));

        // the provider refuses once: the draft stays, FAILED with the error
        einvoice.failNext();
        opPost(t + "/invoices/" + id + "/issue", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.invoice.status").value("DRAFT"))
                .andExpect(jsonPath("$.invoice.einvoiceStatus").value("FAILED"));
        ResultActions issued = opPost(t + "/invoices/" + id + "/issue", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.invoice.status").value("ISSUED"))
                .andExpect(jsonPath("$.invoice.einvoiceStatus").value("ISSUED"))
                .andExpect(jsonPath("$.invoice.dueDate").value(LocalDate.now().plusDays(30).toString()));
        assertThat(read(issued, "$.invoice.einvoiceNo")).isNotBlank();
        assertThat(read(issued, "$.invoice.paymentRef")).startsWith("YH");
        assertThat(count("select count(*) from saas.usage_record where tenant_id = ? and usage_month = ? and not is_frozen",
                tenant, month.atDay(1))).isZero();
        assertThat(count("select count(*) from saas.billing_notice where tenant_id = ? and kind = 'INVOICE_ISSUED'",
                tenant)).isEqualTo(1);
        assertThat(count("select count(*) from saas.outbox_event where tenant_id = ? and event_type = 'saas.InvoiceStatusChanged'",
                tenant)).isEqualTo(1);
        // an issued invoice is a legal document
        assertThatThrownBy(() -> ADMIN.update("update saas.invoice set total_amount = 1, subtotal_amount = 1, vat_amount = 0 "
                + "where id = ?::uuid", id)).hasMessageContaining("immutable");
        opDelete(t + "/invoices/" + id).andExpect(status().isConflict());
        opPost(t + "/invoices", "{\"day\":\"" + month.atDay(1) + "\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("invoice-issued"));

        // adjustment: -100k agreed with the buyer
        opPost(t + "/invoices/" + id + "/adjustments", "{\"lines\":[{\"description\":\"x\",\"amount\":-1}]}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("reason-required"));
        ResultActions adj = opPost(t + "/invoices/" + id + "/adjustments", """
                {"reason":"Biên bản điều chỉnh: giảm 5 NV hr","lines":[{"itemCode":"hr","description":"Giảm 5 NV","amount":-100000}]}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.invoice.kind").value("ADJUSTMENT"))
                .andExpect(jsonPath("$.invoice.adjustsInvoiceId").value(id));
        assertThat(num(adj, "$.invoice.total")).isEqualByComparingTo("-108000");
        assertThat(einvoice.requests().getLast().original()).isNotNull();
        assertThat(num(opGet(t + "/invoices/" + id), "$.balance")).isEqualByComparingTo("3456000");

        // replacement recalculated after a manual correction of the headcount (+20 hr: 57 > 50 committed)
        billable(tenant, month, "hr", 20, "MANUAL_ADJUSTMENT");
        ResultActions rep = opPost(t + "/invoices/" + id + "/replacement", "{\"reason\":\"Sai số NV tính phí\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.invoice.kind").value("REPLACEMENT"))
                .andExpect(jsonPath("$.invoice.replacesInvoiceId").value(id));
        assertThat(num(rep, "$.invoice.total")).isEqualByComparingTo("3715200");
        opGet(t + "/invoices/" + id).andExpect(jsonPath("$.invoice.status").value("REPLACED"));

        // the owner sees the issued invoices, never a draft; another tenant sees none
        TestUser owner = owner(tenant);
        asGet(owner, "/api/v1/saas/billing/invoices").andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
        asGet(owner, "/api/v1/saas/billing/invoices/" + read(rep, "$.invoice.id")).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(3));

        // the month-start run does not draft a period that has an invoice
        opPost(BIL + "/invoice-runs", "{\"day\":\"" + month.plusMonths(1).atDay(1) + "\"}").andExpect(status().isOk());
        assertThat(count("select count(*) from saas.invoice where tenant_id = ? and kind = 'ORIGINAL'", tenant))
                .isEqualTo(1);
    }

    @Test
    void theMonthStartRunDraftsTheEndedPeriodOfAMonthlySubscription() throws Exception {
        String sfx = sfx();
        UUID tenant = tenant(sfx, planVersion(sfx));
        priceBook(sfx, tenant);
        YearMonth month = YearMonth.now().minusMonths(1);
        opPost(BIL + "/invoice-runs", "{\"day\":\"" + month.plusMonths(1).atDay(1) + "\"}").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("""
                select status from saas.invoice where tenant_id = ? and kind = 'ORIGINAL' and period_from = ?""",
                String.class, tenant, month.atDay(1))).isEqualTo("DRAFT");
        opGet(BIL + "/invoices?tenantId=" + tenant).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
    }
}
