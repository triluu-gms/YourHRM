package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/**
 * US-PAY-114 (NFR-PAY-011) through the REST API: vi/en labels, the GL journal for people in Vietnamese or English with
 * VND amounts ("." thousands, no decimals) next to the unchanged machine layout, and the diacritics rule of bank files.
 */
class PayrollI18nIT extends PayoutTestBase {

    @Test
    void labelsAndOutputsInVietnameseAndEnglish() throws Exception {
        World w = world("pay-i18n");
        mvc.perform(get("/api/v1/payroll/labels").param("lang", "en").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.lang").value("en"))
                .andExpect(jsonPath("$.labels['run.status.APPROVED']").value("Approved"));
        mvc.perform(get("/api/v1/payroll/labels").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.labels['run.status.APPROVED']").value("Đã duyệt"))
                .andExpect(jsonPath("$.labels['gl.column.debit']").value("Nợ"));

        String run = "/api/v1/payroll/runs/" + w.run();
        for (String[] m : new String[][] {{"BASE_SALARY", "642", "334"}, {"SI_EE", "334", "3383"},
                {"PIT", "334", "3335"}, {"SI_ER", "642", "3383"}, {"TU_ER", "642", "3382"}, {"NET_PAY", "334", "112"}}) {
            postJson(w.pay(), "/api/v1/payroll/gl-mappings", """
                    {"legalEntityId":"%s","componentCode":"%s","debitAccount":"%s","creditAccount":"%s",
                     "validFrom":"2027-01-01"}""".formatted(w.le(), m[0], m[1], m[2])).andExpect(status().isCreated());
        }
        UUID gl = UUID.fromString(JsonPath.read(postJson(w.pay(), run + "/gl-journals", "{}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.journal.id"));
        String file = "/api/v1/payroll/gl-journals/" + gl + "/file";

        // for people: Vietnamese headers, VND amounts
        byte[] xlsx = mvc.perform(get(file).param("format", "xlsx").param("lang", "vi").with(as(w.pay())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Row h = wb.getSheetAt(0).getRow(0);
            assertThat(h.getCell(0).getStringCellValue()).isEqualTo("Số bút toán");
            assertThat(h.getCell(3).getStringCellValue()).isEqualTo("Tài khoản");
            boolean found = false;
            for (int r = 1; r <= wb.getSheetAt(0).getLastRowNum(); r++) {
                Row row = wb.getSheetAt(0).getRow(r);
                if ("3382".equals(row.getCell(3).getStringCellValue())) {
                    assertThat(row.getCell(5).getStringCellValue()).isEqualTo("900.000");
                    found = true;
                }
                assertThat(row.getCell(4).getStringCellValue()).doesNotContain(",");
            }
            assertThat(found).isTrue();
        }
        String en = mvc.perform(get(file).param("lang", "en").with(as(w.pay()))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(en).startsWith("﻿Journal no.,Posting date,Line,Account,Debit,Credit").contains(",3382,0,900.000,");
        // the machine layout for the ERP import is unchanged
        String machine = mvc.perform(get(file).with(as(w.pay()))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(machine).startsWith("﻿journal_no,posting_date").contains(",3382,0,900000,");

        // bank file: the Vietnamese description, stripped of diacritics for a bank that needs ASCII
        String tpl = JsonPath.read(postJson(w.pay(), "/api/v1/payroll/bank-file-templates", """
                {"code":"I18N","bankCode":"%s","name":"Lương","fileFormat":"CSV",
                 "layout":{"diacritics":false,"detail":[{"name":"Noi dung","source":"DESCRIPTION"},
                   {"name":"So tien","source":"AMOUNT"}]}}""".formatted(w.payBank())).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id");
        String gen = postJson(w.pay(), run + "/bank-files", "{\"templateId\":\"" + tpl + "\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String content = mvc.perform(get("/api/v1/payroll/bank-files/" + JsonPath.read(gen, "$.files[0].id")
                + "/content").with(as(w.pay()))).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(content).contains("Luong thang 01/2027,17500000").doesNotContain("Lương");
    }
}
