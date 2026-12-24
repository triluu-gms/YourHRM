package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-PAY-111 / BR-PAY-112 (Dev4 pay-p2) through the REST API as {@code yhrm_app_pay}: the net split over a People
 * split account and the REMAINDER account, the cash part of MIXED / CASH payment methods as the run's cash pay list,
 * then the control of the file: hash at generation equal to the download's, finance approval by someone else than
 * the generator, the database lock, a paid cash part blocking regeneration, the bank's result file import (once),
 * and the reconciliation with masked account numbers.
 */
class SplitPaymentControlIT extends PayoutTestBase {

    @Test
    void splitPaymentCashAndFileControl() throws Exception {
        World w = world("pay-split-control");
        Emp a = w.emps().get(0);
        Emp b = w.emps().get(1);
        Emp c = w.emps().get(2);
        UUID p2Role = FIX.role(w.tenant(), "PAY_P2", false, PayrollPermissions.PAYMENT_METHOD_VIEW,
                PayrollPermissions.PAYMENT_METHOD_UPDATE, PayrollPermissions.BANKFILE_APPROVE,
                PayrollPermissions.BANKFILE_STATUS);
        FIX.assign(w.pay(), p2Role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID finRole = FIX.role(w.tenant(), "PAY_FIN", false, PayrollPermissions.RUN_VIEW,
                PayrollPermissions.BANKFILE_VIEW, PayrollPermissions.BANKFILE_APPROVE,
                PayrollPermissions.BANKFILE_STATUS);
        TestUser fin = FIX.user(w.tenant(), "payout-fin-" + w.suffix() + "@test.local");
        FIX.assign(fin, finRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        ADMIN.update("insert into core.setting_value (tenant_id, setting_key, value) values (?, ?, ?::jsonb)",
                w.tenant(), "pay.bank_file_controls", "{\"financeApproval\": true}");

        // A: 20 % into a second account at the other bank, the rest into the REMAINDER account
        splitAccount(w.hr(), w.approver(), a.employee().personId(), w.otherBank(), "1903000777888", "NGUYEN ANH");
        // B: 10 % in cash; C (no account, net 8,950,000): all in cash
        postJson(w.pay(), "/api/v1/payroll/payment-methods", """
                {"employmentId":"%s","method":"MIXED","cashType":"PERCENT","cashValue":10,"validFrom":"2026-01-01",
                 "reason":"employee request"}""".formatted(b.employee().employmentId()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.method").value("MIXED"));
        postJson(w.pay(), "/api/v1/payroll/payment-methods", """
                {"employmentId":"%s","method":"MIXED","cashType":"PERCENT","cashValue":100,"validFrom":"2026-01-01"}
                """.formatted(c.employee().employmentId()))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-cash-value"));
        postJson(w.pay(), "/api/v1/payroll/payment-methods", """
                {"employmentId":"%s","method":"CASH","validFrom":"2026-01-01","reason":"no bank account"}"""
                .formatted(c.employee().employmentId())).andExpect(status().isCreated());
        postJson(w.otherLe(), "/api/v1/payroll/payment-methods", """
                {"employmentId":"%s","method":"CASH","validFrom":"2026-01-01"}""".formatted(a.employee()
                .employmentId())).andExpect(status().isForbidden());

        String base = "/api/v1/payroll/runs/" + w.run() + "/bank-files";
        String both = template(w, "OUT-BOTH", "BOTH");
        String gen = postJson(w.pay(), base, "{\"templateId\":\"%s\"}".formatted(both))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.files[0].lineCount").value(3))
                // A 3,500,000 + 14,000,000; B 13,425,000 - 1,342,500 cash
                .andExpect(jsonPath("$.files[0].totalAmount").value(29582500))
                .andExpect(jsonPath("$.missing.length()").value(0))
                .andExpect(jsonPath("$.cash.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat(gen).doesNotContain("1903000777888").doesNotContain("0071000123456");
        UUID file = UUID.fromString(JsonPath.read(gen, "$.files[0].id"));
        String sha = JsonPath.read(gen, "$.files[0].fileSha256");
        List<Number> cashAmounts = JsonPath.read(gen, "$.cash[*].amount");
        assertThat(cashAmounts).extracting(Number::longValue).containsExactly(1342500L, 8950000L);
        UUID cashC = UUID.fromString(JsonPath.read(gen, "$.cash[1].id"));

        // hash: the download renders the same bytes
        byte[] content = mvc.perform(get("/api/v1/payroll/bank-files/" + file + "/content").with(as(w.pay())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content))).isEqualTo(sha);
        assertThat(new String(content, StandardCharsets.UTF_8))
                .contains("1,1903000777888," + w.otherBank() + ",NGUYEN ANH,3500000,NAPAS")
                .contains("2,0071000123456," + w.payBank() + ",NGUYEN ANH,14000000,SAME_BANK")
                .contains("3,1903000222333," + w.otherBank() + ",TRAN BINH,12082500,NAPAS");

        // lock: the content of a generated file cannot change, even in SQL
        assertThatThrownBy(() -> ADMIN.update("update pay.bank_payment_line set amount = amount + 1 where file_id = ?",
                file)).hasMessageContaining("locked");

        // a paid cash part blocks the regeneration
        postJson(w.pay(), "/api/v1/payroll/cash-payments/" + cashC + "/paid", "{\"receiptNo\":\"PC-001\",\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
        postJson(w.pay(), base, "{\"templateId\":\"%s\",\"reason\":\"again\"}".formatted(both))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("cash-paid"));

        // finance approval: required by the setting, never by the generator
        postJson(w.pay(), "/api/v1/payroll/bank-files/" + file + "/sent", "{\"version\":0}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("bank-file-not-approved"));
        postJson(w.pay(), "/api/v1/payroll/bank-files/" + file + "/approve", "{\"version\":0}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("sod-generator-cannot-approve"));
        postJson(fin, "/api/v1/payroll/bank-files/" + file + "/approve", "{\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FINANCE_APPROVED"));
        postJson(w.pay(), "/api/v1/payroll/bank-files/" + file + "/sent", "{\"version\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SENT"));
        assertThat(ADMIN.queryForList("select status from pay.bank_payment_line where file_id = ?", String.class,
                file)).containsOnly("SENT");

        // the bank's result: lines 1-2 paid, 3 rejected, one row matching nothing
        byte[] result = """
                STT;Số tài khoản;Số tiền;Trạng thái;Mã GD;Lý do
                1;1903000777888;3500000;Thành công;FT001;
                2;0071000123456;14000000;Thành công;FT002;
                3;1903000222333;12082500;Thất bại;;Sai tên người nhận
                ;9999;1;Thành công;FT009;
                """.getBytes(StandardCharsets.UTF_8);
        upload(w.pay(), file, result).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.paidCount").value(2))
                .andExpect(jsonPath("$.summary.rejectedCount").value(1))
                .andExpect(jsonPath("$.summary.unmatchedCount").value(1))
                .andExpect(jsonPath("$.summary.fileStatusAfter").value("PARTIALLY_REJECTED"))
                .andExpect(jsonPath("$.rows[3].matchResult").value("UNMATCHED"));
        upload(w.pay(), file, result).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("status-file-already-imported"));
        upload(w.otherLe(), file, "STT,Status\n1,OK\n".getBytes(StandardCharsets.UTF_8))
                .andExpect(status().isForbidden());

        String rec = mvc.perform(get("/api/v1/payroll/bank-files/" + file + "/reconciliation").with(as(fin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PARTIALLY_REJECTED"))
                .andExpect(jsonPath("$.byStatus.PAID.count").value(2))
                .andExpect(jsonPath("$.byStatus.REJECTED.amount").value(12082500))
                .andExpect(jsonPath("$.outstandingAmount").value(12082500))
                .andExpect(jsonPath("$.rejected[0].accountNoMasked").value("****2333"))
                .andExpect(jsonPath("$.rejected[0].rejectReason").value("Sai tên người nhận"))
                .andExpect(jsonPath("$.cashPending.amount").value(1342500))
                .andExpect(jsonPath("$.cashPaid.amount").value(8950000))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(rec).doesNotContain("1903000222333").doesNotContain("0071000123456");
        List<String> actions = JsonPath.read(rec, "$.events[*].action");
        assertThat(actions).contains("GENERATED", "DOWNLOADED", "FINANCE_APPROVED", "SENT", "STATUS_IMPORTED",
                "PARTIALLY_REJECTED");
        assertThat(ADMIN.queryForList("select account_no_last4 from pay.bank_status_import_row", String.class))
                .allSatisfy(l -> assertThat(l == null || l.length() <= 4).isTrue());
    }

    private org.springframework.test.web.servlet.ResultActions upload(TestUser u, UUID file, byte[] csv)
            throws Exception {
        return mvc.perform(multipart("/api/v1/payroll/bank-files/" + file + "/status-imports")
                .file(new MockMultipartFile("file", "ket-qua.csv", "text/csv", csv)).with(as(u)));
    }

    private void splitAccount(TestUser hr, TestUser approver, UUID person, String bank, String no, String holder)
            throws Exception {
        String body = postJson(hr, "/api/v1/people/persons/" + person + "/bank-accounts", """
                {"bankCode":"%s","accountNo":"%s","holderName":"%s","splitType":"PERCENT","splitValue":20,
                 "validFrom":"2026-01-01"}""".formatted(bank, no, holder)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(body, "$.account.id"));
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, id);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
    }
}
