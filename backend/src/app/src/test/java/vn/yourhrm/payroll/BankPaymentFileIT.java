package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * US-PAY-100 through the REST API as {@code yhrm_app_pay}: the bank file of an approved run per payer account, with
 * People's account numbers sealed per line and masked on screen, same-bank / interbank split into two files,
 * regeneration, the download rendered again from the lines, the audit, and scope (other legal entity = 404).
 */
class BankPaymentFileIT extends PayoutTestBase {

    String template(World w, String code, String scope) throws Exception {
        String body = postJson(w.pay(), "/api/v1/payroll/bank-file-templates", """
                {"code":"%s","bankCode":"%s","name":"Lương","fileFormat":"CSV","transferScope":"%s",
                 "layout":{"diacritics":false,"header":[{"name":"TK chi","source":"PAYER_ACCOUNT_NO"},
                   {"name":"Tong","source":"TOTAL_AMOUNT"}],
                   "detail":[{"name":"STT","source":"LINE_NO"},{"name":"TK","source":"ACCOUNT_NO"},
                   {"name":"NH","source":"BANK_CODE"},{"name":"Ten","source":"PAYEE_NAME"},
                   {"name":"Tien","source":"AMOUNT"},{"name":"Loai","source":"TRANSFER_TYPE"}]}}"""
                .formatted(code, w.payBank(), scope)).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    @Test
    void filesOfAnApprovedRunPerPayerAccount() throws Exception {
        World w = world("pay-bank-files");
        String base = "/api/v1/payroll/runs/" + w.run() + "/bank-files";
        String both = template(w, "OUT-BOTH", "BOTH");

        // scope: another legal entity's user does not see the run
        postJson(w.otherLe(), base, "{\"templateId\":\"%s\"}".formatted(both)).andExpect(status().isNotFound());

        String gen = postJson(w.pay(), base, "{\"templateId\":\"%s\"}".formatted(both))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.generation").value(1))
                .andExpect(jsonPath("$.files.length()").value(1))
                .andExpect(jsonPath("$.files[0].transferScope").value("BOTH"))
                .andExpect(jsonPath("$.files[0].lineCount").value(2))
                .andExpect(jsonPath("$.files[0].totalAmount").value(30925000))
                .andExpect(jsonPath("$.files[0].payerAccountMasked").value("****9888"))
                .andExpect(jsonPath("$.missing.length()").value(1))
                .andExpect(jsonPath("$.missing[0].employeeNo").value(w.emps().get(2).no()))
                .andExpect(jsonPath("$.missing[0].reason").value("NO_ACCOUNT"))
                .andReturn().getResponse().getContentAsString();
        assertThat(gen).doesNotContain("0071000123456").doesNotContain("1903000222333")
                .doesNotContain("0011000999888");
        UUID file1 = UUID.fromString(JsonPath.read(gen, "$.files[0].id"));

        // stored sealed, masked on screen
        Map<String, Object> line = ADMIN.queryForMap("""
                select account_no_enc, account_no_last4, subject_key_version, transfer_type, person_id
                  from pay.bank_payment_line where file_id = ? and line_no = 1""", file1);
        assertThat(new String((byte[]) line.get("account_no_enc"), StandardCharsets.ISO_8859_1))
                .doesNotContain("0071000123456");
        assertThat(line).containsEntry("account_no_last4", "3456").containsEntry("transfer_type", "SAME_BANK")
                .containsEntry("person_id", w.emps().get(0).employee().personId());
        mvc.perform(get("/api/v1/payroll/bank-files/" + file1).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].accountNoMasked").value("****3456"))
                .andExpect(jsonPath("$.lines[1].transferType").value("NAPAS"))
                .andExpect(jsonPath("$.lines[0].accountNo").doesNotExist());

        // the download: rendered again from the lines with the payer's number from Core
        String csv = mvc.perform(get("/api/v1/payroll/bank-files/" + file1 + "/content").with(as(w.pay())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).startsWith("0011000999888,30925000\r\nSTT,TK,NH,Ten,Tien,Loai\r\n")
                .contains("1,0071000123456," + w.payBank() + ",NGUYEN ANH,17500000,SAME_BANK")
                .contains("2,1903000222333," + w.otherBank() + ",TRAN BINH,13425000,NAPAS");
        mvc.perform(get("/api/v1/payroll/bank-files/" + file1 + "/content").with(as(w.otherLe())))
                .andExpect(status().isNotFound());

        // same-bank and interbank in two files; the first generation is cancelled
        String same = template(w, "OUT-SAME", "SAME_BANK");
        String inter = template(w, "OUT-INTER", "INTERBANK");
        postJson(w.pay(), base, "{\"templateId\":\"%s\"}".formatted(same))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("bank-file-template-scope"));
        String split = postJson(w.pay(), base, """
                {"templateId":"%s","interbankTemplateId":"%s","paymentDate":"2027-02-05"}""".formatted(same, inter))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.generation").value(2))
                .andExpect(jsonPath("$.files[0].transferScope").value("SAME_BANK"))
                .andExpect(jsonPath("$.files[0].lineCount").value(1))
                .andExpect(jsonPath("$.files[1].transferScope").value("INTERBANK"))
                .andExpect(jsonPath("$.files[1].totalAmount").value(13425000))
                .andExpect(jsonPath("$.files[1].paymentDate").value("2027-02-05"))
                .andReturn().getResponse().getContentAsString();
        UUID interFile = UUID.fromString(JsonPath.read(split, "$.files[1].id"));
        mvc.perform(get(base).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].status").value("CANCELLED"));
        mvc.perform(get("/api/v1/payroll/bank-files/" + file1 + "/content").with(as(w.pay())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("bank-file-cancelled"));

        // sent: no more regeneration
        postJson(w.pay(), "/api/v1/payroll/bank-files/" + interFile + "/sent", "{\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SENT"));
        postJson(w.pay(), base, "{\"templateId\":\"%s\"}".formatted(both)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("bank-file-sent"));

        // audit: generation and download recorded against the run, no account number in the details
        List<Map<String, Object>> audit = ADMIN.queryForList("""
                select action, change::text as details from audit.audit_event
                 where tenant_id = ? and object_id = ? and action in ('GENERATE','DOWNLOAD') order by occurred_at, id""",
                w.tenant(), w.run());
        assertThat(audit).extracting(a -> a.get("action")).containsExactly("GENERATE", "DOWNLOAD", "GENERATE");
        assertThat(audit).allSatisfy(a -> assertThat((String) a.get("details")).doesNotContain("0071000123456"));
    }

    @Test
    void onlyAnApprovedRunGetsFiles() throws Exception {
        World w = world("pay-bank-files-draft");
        UUID draft = RunFixtures.run(ADMIN, w.tenant(), w.group(), w.period(), w.le(), "CALCULATED");
        String both = template(w, "OUT-BOTH", "BOTH");
        postJson(w.pay(), "/api/v1/payroll/runs/" + draft + "/bank-files", "{\"templateId\":\"%s\"}"
                .formatted(both)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("run-not-approved"));
    }
}
