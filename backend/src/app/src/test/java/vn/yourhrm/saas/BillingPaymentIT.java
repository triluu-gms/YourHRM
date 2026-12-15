package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.saas.internal.infra.billing.DevPaymentGateway;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-SAAS-016: the owner of a tenant suspended by dunning pays online; the gateway's signed callback (anonymous,
 * idempotent) settles the invoice and reactivates the tenant at once. Bank statement lines carrying the payment
 * reference are matched automatically, the others are matched by hand or ignored with a note; a bank reference is
 * imported once.
 */
class BillingPaymentIT extends BillingTestBase {

    static final String BIL = "/api/v1/platform/billing";

    @Autowired
    DevPaymentGateway gateway;

    String issue(UUID tenant) throws Exception {
        YearMonth month = YearMonth.from(today()).minusMonths(1);
        String id = read(opPost(BIL + "/tenants/" + tenant + "/invoices", "{\"day\":\"" + month.atDay(1) + "\"}")
                .andExpect(status().isCreated()), "$.invoice.id");
        opPost(BIL + "/tenants/" + tenant + "/invoices/" + id + "/issue", null).andExpect(status().isOk());
        return id;
    }

    ResultActions callback(String body, String signature) throws Exception {
        return mvc.perform(post("/api/v1/public/payments/dev/callback").contentType(MediaType.APPLICATION_JSON)
                .header("X-Signature", signature).content(body));
    }

    @Test
    void anOnlinePaymentSettlesTheInvoiceAndLiftsTheDunningSuspension() throws Exception {
        String sfx = sfx();
        UUID tenant = tenant(sfx, planVersion(sfx));
        priceBook(sfx, tenant);
        String invoice = issue(tenant);
        LocalDate today = today();
        ADMIN.update("update saas.invoice set due_date = ? where tenant_id = ?", today.minusDays(31), tenant);
        opPost(BIL + "/dunning-runs", "{\"day\":\"" + today + "\"}").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, tenant))
                .isEqualTo("SUSPENDED");

        TestUser owner = owner(tenant);
        ResultActions started = asPost(owner, "/api/v1/saas/billing/invoices/" + invoice + "/payments",
                "{\"returnUrl\":\"https://app/billing\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.provider").value("DEV"));
        String txn = read(started, "$.providerTxnId");
        assertThat(selfServiceAudits("PAYMENT_STARTED", tenant, owner.userId())).isEqualTo(1);
        assertThat(read(started, "$.checkoutUrl")).contains(txn);
        String amount = read(started, "$.amount");

        String body = "{\"txnId\":\"" + txn + "\",\"status\":\"SUCCEEDED\",\"amount\":" + amount + "}";
        callback(body, "deadbeef").andExpect(status().isUnauthorized());
        callback(body, gateway.sign(body)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
        callback(body, gateway.sign(body)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));

        assertThat(ADMIN.queryForObject("select status from saas.invoice where id = ?::uuid", String.class, invoice))
                .isEqualTo("PAID");
        assertThat(ADMIN.queryForObject("select paid_amount = total_amount from saas.invoice where id = ?::uuid",
                Boolean.class, invoice)).isTrue();
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, tenant))
                .isEqualTo("ACTIVE");
        assertThat(count("select count(*) from saas.dunning_event where tenant_id = ? and action = 'REACTIVATE'",
                tenant)).isEqualTo(1);
        asGet(owner, "/api/v1/saas/billing/payments").andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        // nothing left to pay
        asPost(owner, "/api/v1/saas/billing/invoices/" + invoice + "/payments", null).andExpect(status().isConflict());
    }

    @Test
    void bankStatementLinesAreMatchedByReferenceOrByHand() throws Exception {
        String sfx = sfx();
        UUID tenant = tenant(sfx, planVersion(sfx));
        priceBook(sfx, tenant);
        String invoice = issue(tenant);
        String ref = ADMIN.queryForObject("select payment_ref from saas.invoice where id = ?::uuid", String.class,
                invoice);
        String spaced = ref.substring(0, 6) + " " + ref.substring(6);

        String statement = """
                {"statementRef":"VCB-%1$s","lines":[
                  {"bankTxnRef":"FT-%1$s-1","valueDate":"%2$s","amount":1000000,"content":"CONG TY %1$s TT HD %3$s"},
                  {"bankTxnRef":"FT-%1$s-2","valueDate":"%2$s","amount":2240000,"content":"CK THANH TOAN PHI"},
                  {"bankTxnRef":"FT-%1$s-3","valueDate":"%2$s","amount":50000,"content":"LAI TIEN GUI"}]}"""
                .formatted(sfx, today(), spaced);
        opPost(BIL + "/reconciliation/statements", statement).andExpect(status().isOk())
                .andExpect(jsonPath("$.imported").value(3)).andExpect(jsonPath("$.matched").value(1));
        opPost(BIL + "/reconciliation/statements", statement).andExpect(status().isOk())
                .andExpect(jsonPath("$.imported").value(0)).andExpect(jsonPath("$.duplicates").value(3));
        assertThat(ADMIN.queryForObject("select status from saas.invoice where id = ?::uuid", String.class, invoice))
                .isEqualTo("ISSUED");

        UUID second = ADMIN.queryForObject("select id from saas.bank_statement_line where bank_txn_ref = ?",
                UUID.class, "FT-" + sfx + "-2");
        UUID third = ADMIN.queryForObject("select id from saas.bank_statement_line where bank_txn_ref = ?",
                UUID.class, "FT-" + sfx + "-3");
        opPost(BIL + "/reconciliation/lines/" + third + "/ignore", "{}").andExpect(status().isUnprocessableEntity());
        opPost(BIL + "/reconciliation/lines/" + third + "/ignore", "{\"note\":\"Lãi ngân hàng\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IGNORED"));
        opPost(BIL + "/reconciliation/lines/" + second + "/match",
                "{\"tenantId\":\"" + tenant + "\",\"invoiceId\":\"" + invoice + "\",\"note\":\"KH xác nhận qua e-mail\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("MATCHED"));
        assertThat(ADMIN.queryForObject("select status from saas.invoice where id = ?::uuid", String.class, invoice))
                .isEqualTo("PAID");
        opGet(BIL + "/payments?tenantId=" + tenant).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        opPost(BIL + "/tenants/" + tenant + "/invoices/" + invoice + "/payments",
                "{\"amount\":1,\"reference\":\"x\"}").andExpect(status().isConflict());
    }
}
