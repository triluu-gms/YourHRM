package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * EP-SAAS-07 reporting framework (US-SAAS-046..049) through the REST API: one catalogue of the modules' reports
 * (People's roster, Core's audit log), preview with "data as of", exports to xlsx / CSV / PDF with Vietnamese text,
 * the generic list-export contract (filters + visible columns), Core's data scope and field masking on every row, the
 * export permission, and the audit of every export.
 */
class ReportingFrameworkIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    record World(UUID tenant, UUID le, UUID le2, TestUser admin, TestUser scoped, TestUser noExport) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        OrgUnit u1 = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        OrgUnit u2 = FIX.orgUnit(tenant, "U2", null, le2, null, TestFixtures.EPOCH, null);
        PPL.employee(tenant, le, u1, "Nguyễn Thị", "Ánh", LocalDate.of(2025, 1, 6));
        PPL.employee(tenant, le2, u2, "Trần Văn", "Đức", LocalDate.of(2025, 1, 6));
        List<String> all = new ArrayList<>(FIX.allCorePermissions());
        all.addAll(PPL.allHrPermissions());
        all.add(SaasPermissions.REPORT_VIEW);
        all.add(SaasPermissions.REPORT_EXPORT);
        UUID adminRole = FIX.role(tenant, "REPORT_ALL", false, all.toArray(String[]::new));
        TestUser admin = FIX.user(tenant, "rep-admin-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        // LE1 only, personal data masked
        TestUser scoped = PPL.userWith(tenant, "LEGAL_ENTITY", List.of(le), PeoplePermissions.EMPLOYEE_VIEW,
                PeoplePermissions.EMPLOYEE_EXPORT, SaasPermissions.REPORT_VIEW, SaasPermissions.REPORT_EXPORT);
        ADMIN.update("""
                update core.role_permission set field_mask_level = 'PII' where tenant_id = ? and role_id in
                  (select role_id from core.role_assignment where tenant_id = ? and user_id = ?)""", tenant, tenant,
                scoped.userId());
        TestUser noExport = PPL.userWith(tenant, "TENANT", List.of(), PeoplePermissions.EMPLOYEE_VIEW,
                SaasPermissions.REPORT_VIEW, SaasPermissions.REPORT_EXPORT);
        return new World(tenant, le, le2, admin, scoped, noExport);
    }

    ResultActions postJson(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void catalogueListsTheModulesReportsTheCallerMayRun() throws Exception {
        World w = world("rep-cat");
        mvc.perform(get("/api/v1/saas/reports").with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.module == 'hr')].reports[*].code").value(
                        org.hamcrest.Matchers.hasItem("hr.employee_roster")))
                .andExpect(jsonPath("$[?(@.module == 'core')].reports[*].code").value(
                        org.hamcrest.Matchers.hasItem("core.audit_log")))
                // a LIST is exported from its screen, not listed in the catalogue
                .andExpect(jsonPath("$[*].reports[?(@.code == 'hr.employees')]").isEmpty());
        // the scoped user holds no core.audit.view: the audit report is neither listed nor reachable
        mvc.perform(get("/api/v1/saas/reports").with(as(w.scoped()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.module == 'core')]").isEmpty());
        mvc.perform(get("/api/v1/saas/reports/core.audit_log").with(as(w.scoped())))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/saas/reports/hr.employee_roster").with(as(w.scoped()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.parameters[*].name").value(org.hamcrest.Matchers.hasItems("asOf", "status")))
                .andExpect(jsonPath("$.columns[2].sensitivity").value("PII"))
                .andExpect(jsonPath("$.canExport").value(true));
        TestUser nobody = FIX.user(w.tenant(), "nobody-" + w.tenant().toString().substring(24) + "@test.local");
        mvc.perform(get("/api/v1/saas/reports").with(as(nobody))).andExpect(status().isForbidden());
    }

    @Test
    void previewAndExportsApplyScopeAndMasking() throws Exception {
        World w = world("rep-scope");
        postJson(w.admin(), "/api/v1/saas/reports/hr.employee_roster/preview", "{\"parameters\":{}}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.dataAsOf").isNotEmpty())
                .andExpect(jsonPath("$.rows[0][1]").value("Nguyễn Thị Ánh"))
                .andExpect(jsonPath("$.rows[0][2]").value("17/05/1990"))
                .andExpect(jsonPath("$.maskLevel").value("NONE"));
        // LE1 only, and personal data masked
        postJson(w.scoped(), "/api/v1/saas/reports/hr.employee_roster/preview", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0][1]").value("Nguyễn Thị Ánh"))
                .andExpect(jsonPath("$.rows[0][2]").value("••••"))
                .andExpect(jsonPath("$.maskLevel").value("PII"));
        postJson(w.admin(), "/api/v1/saas/reports/hr.employee_roster/preview", "{\"parameters\":{},\"limit\":1}")
                .andExpect(jsonPath("$.rows.length()").value(1)).andExpect(jsonPath("$.truncated").value(true));
        postJson(w.admin(), "/api/v1/saas/reports/hr.employee_roster/preview",
                "{\"parameters\":{\"colour\":\"red\"}}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown-parameter"));
        postJson(w.admin(), "/api/v1/saas/reports/hr.employee_roster/preview",
                "{\"parameters\":{\"status\":\"SLEEPING\"}}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-parameter"));

        // xlsx: title, parameters, data-as-of, header, rows; Vietnamese intact
        byte[] xlsx = postJson(w.admin(), "/api/v1/saas/reports/hr.employee_roster/export",
                "{\"parameters\":{\"legalEntityId\":\"" + w.le2() + "\"},\"format\":\"xlsx\"}")
                .andExpect(status().isOk()).andExpect(header().string("X-Row-Count", "1"))
                .andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet s = wb.getSheetAt(0);
            assertThat(s.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Danh sách lao động tại ngày");
            assertThat(s.getRow(2).getCell(0).getStringCellValue()).startsWith("Dữ liệu tại thời điểm: ");
            assertThat(s.getRow(4).getCell(1).getStringCellValue()).isEqualTo("Họ và tên");
            assertThat(s.getRow(5).getCell(1).getStringCellValue()).isEqualTo("Trần Văn Đức");
        }

        // PDF with the embedded Vietnamese font
        byte[] pdf = postJson(w.scoped(), "/api/v1/saas/reports/hr.employee_roster/export",
                "{\"format\":\"pdf\",\"lang\":\"en\"}").andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andReturn().getResponse().getContentAsByteArray();
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            String text = new PDFTextStripper().getText(doc).replaceAll("\\s+", " ");
            assertThat(text).contains("Employee roster").contains("Nguyễn Thị Ánh").doesNotContain("Trần Văn Đức")
                    .doesNotContain("17/05/1990");
        }

        // every export is audited as a personal-data export with report, format and row count
        assertThat(ADMIN.queryForList("""
                select change ->> 'report' || ':' || (change ->> 'format') || ':' || (change ->> 'rows')
                  from audit.audit_event where tenant_id = ? and action = 'PERSONAL_DATA_EXPORTED'
                   and change ->> 'via' = 'saas.reporting' order by occurred_at, id""", String.class, w.tenant()))
                .containsExactly("hr.employee_roster:XLSX:1", "hr.employee_roster:PDF:1");
    }

    @Test
    void listExportTakesTheScreenFiltersAndVisibleColumns() throws Exception {
        World w = world("rep-list");
        mvc.perform(get("/api/v1/saas/exports/lists/hr.employees").with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.report.kind").value("LIST"));
        String csv = postJson(w.admin(), "/api/v1/saas/exports/lists/hr.employees", """
                {"parameters":{"q":"nguyen thi"},"format":"csv","columns":["fullName","employeeNo","birthDate"]}""")
                .andExpect(status().isOk()).andExpect(header().string("X-Row-Count", "1"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String[] lines = csv.split("\r\n");
        assertThat(lines[0]).isEqualTo("﻿Họ và tên,Mã nhân viên,Ngày sinh");
        assertThat(lines[1]).startsWith("Nguyễn Thị Ánh,E").endsWith(",17/05/1990");
        assertThat(lines).hasSize(2);

        String masked = postJson(w.scoped(), "/api/v1/saas/exports/lists/hr.employees", """
                {"format":"csv","columns":["fullName","birthDate"]}""").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(masked.split("\r\n")).containsExactly("﻿Họ và tên,Ngày sinh", "Nguyễn Thị Ánh,••••");

        postJson(w.admin(), "/api/v1/saas/exports/lists/hr.employees", "{\"columns\":[\"salary\"]}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("unknown-column"));
        // a REPORT is not a list, and a list needs the list's export permission
        postJson(w.admin(), "/api/v1/saas/exports/lists/hr.employee_roster", "{}").andExpect(status().isNotFound());
        postJson(w.noExport(), "/api/v1/saas/exports/lists/hr.employees", "{}").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("export-not-permitted"));
    }

    @Test
    void coreAuditLogIsACatalogueReportForTenantWideAuditors() throws Exception {
        World w = world("rep-audit");
        postJson(w.admin(), "/api/v1/saas/exports/lists/hr.employees", "{\"format\":\"csv\"}")
                .andExpect(status().isOk());
        String csv = postJson(w.admin(), "/api/v1/saas/reports/core.audit_log/export",
                "{\"format\":\"csv\",\"parameters\":{\"action\":\"PERSONAL_DATA_EXPORTED\",\"module\":\"hr\"}}").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).startsWith("﻿Thời điểm (giờ VN)").contains("PERSONAL_DATA_EXPORTED");
    }
}
