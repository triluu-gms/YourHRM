package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/**
 * US-PAY-102 through the REST API as {@code yhrm_app_pay}: the GL journal of an approved run from its result lines and
 * the legal entity's GL mappings, refused while a component is unmapped, balanced with the SI / KPCĐ / PIT
 * liabilities, exported as CSV and XLSX (audited), no regeneration after the export, and scope.
 */
class GlJournalExportIT extends PayoutTestBase {

    static final String MAPPINGS = "/api/v1/payroll/gl-mappings";

    void map(World w, String code, String debit, String credit) throws Exception {
        postJson(w.pay(), MAPPINGS, """
                {"legalEntityId":"%s","componentCode":"%s","debitAccount":"%s","creditAccount":"%s",
                 "validFrom":"2027-01-01"}""".formatted(w.le(), code, debit, credit))
                .andExpect(status().isCreated());
    }

    @Test
    void journalOfAnApprovedRunIsBalancedAndExported() throws Exception {
        World w = world("pay-gl-export");
        String base = "/api/v1/payroll/runs/" + w.run() + "/gl-journals";
        map(w, "BASE_SALARY", "642", "334");

        postJson(w.pay(), base, "{}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("gl-mapping-missing"))
                .andExpect(jsonPath("$.unmapped[*].componentCode").isNotEmpty());

        map(w, "SI_EE", "334", "3383");
        map(w, "PIT", "334", "3335");
        map(w, "SI_ER", "642", "3383");
        map(w, "TU_ER", "642", "3382");
        map(w, "NET_PAY", "334", "112");
        postJson(w.otherLe(), base, "{}").andExpect(status().isNotFound());

        String gen = postJson(w.pay(), base, "{}").andExpect(status().isCreated())
                .andExpect(jsonPath("$.journal.status").value("GENERATED"))
                .andExpect(jsonPath("$.journal.postingDate").value("2027-01-31"))
                .andExpect(jsonPath("$.journal.totalDebit").value(100575000))
                .andExpect(jsonPath("$.journal.totalCredit").value(100575000))
                .andExpect(jsonPath("$.lines[?(@.accountCode == '3383' && @.credit > 0)].credit")
                        .value(org.hamcrest.Matchers.containsInAnyOrder(4725000.0, 9675000.0)))
                .andExpect(jsonPath("$.lines[?(@.accountCode == '3382')].credit").value(900000.0))
                .andExpect(jsonPath("$.lines[?(@.accountCode == '3335')].credit").value(400000.0))
                .andReturn().getResponse().getContentAsString();
        UUID first = UUID.fromString(JsonPath.read(gen, "$.journal.id"));
        assertThat(JsonPath.<String>read(gen, "$.journal.journalNo")).endsWith("-GL1");
        // the cost centre goes on the debit side (default segment rule)
        assertThat(JsonPath.<java.util.List<Object>>read(gen, "$.lines[?(@.debit > 0 && @.accountCode == '642'"
                + " && @.componentCode == 'BASE_SALARY')].costCentreId"))
                .containsExactlyInAnyOrder(w.emps().stream().map(e -> e.costCentre().toString()).toArray());

        // FE-BUG-019: the description is the component's name, not its code (a system component still named after
        // its code takes the system name)
        assertThat(JsonPath.<java.util.List<Object>>read(gen, "$.lines[?(@.componentCode == 'BASE_SALARY')]"
                + ".description")).isNotEmpty().allMatch("Lương cơ bản theo ngày công"::equals);

        // regenerated while not exported: the first one is cancelled
        String second = postJson(w.pay(), base, "{\"postingDate\":\"2027-02-05\"}").andExpect(status().isCreated())
                .andExpect(jsonPath("$.journal.postingDate").value("2027-02-05"))
                .andReturn().getResponse().getContentAsString();
        UUID journal = UUID.fromString(JsonPath.read(second, "$.journal.id"));
        mvc.perform(get(base).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("CANCELLED"))
                .andExpect(jsonPath("$[1].journalNo").value(org.hamcrest.Matchers.endsWith("-GL2")));
        mvc.perform(get("/api/v1/payroll/gl-journals/" + first + "/file").with(as(w.pay())))
                .andExpect(status().isConflict());

        // CSV export
        String csv = mvc.perform(get("/api/v1/payroll/gl-journals/" + journal + "/file").with(as(w.pay())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).startsWith("﻿journal_no,posting_date,line_no,account,debit,credit")
                .contains(",2027-02-05,").contains(",3382,0,900000,");
        mvc.perform(get("/api/v1/payroll/gl-journals/" + journal).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.journal.status").value("EXPORTED"))
                .andExpect(jsonPath("$.journal.exportFormat").value("CSV"));
        // XLSX export
        byte[] xlsx = mvc.perform(get("/api/v1/payroll/gl-journals/" + journal + "/file").param("format", "xlsx")
                .with(as(w.pay()))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(wb.getSheetAt(0).getRow(0).getCell(3).getStringCellValue()).isEqualTo("account");
            assertThat(wb.getSheetAt(0).getLastRowNum()).isGreaterThan(5);
        }
        mvc.perform(get("/api/v1/payroll/gl-journals/" + journal + "/file").with(as(w.otherLe())))
                .andExpect(status().isNotFound());
        postJson(w.pay(), base, "{}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("gl-journal-exported"));

        assertThat(ADMIN.queryForList("""
                select action from audit.audit_event where tenant_id = ? and object_id = ?
                   and action in ('GENERATE','EXPORT') order by occurred_at, id""", String.class, w.tenant(), w.run()))
                .containsExactly("GENERATE", "GENERATE", "EXPORT", "EXPORT");
    }
}
