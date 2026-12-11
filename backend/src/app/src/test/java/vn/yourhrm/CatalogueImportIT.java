package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.core.api.DocumentScanResults;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Import types of the employer catalogues (US-CORE-025, BR-CORE-005/020/021/110/112/114): locations, job titles and
 * grades, next to the org-unit and cost-centre types of {@link ImportIT}.
 */
class CatalogueImportIT extends IntegrationTest {

    @Autowired
    DocumentScanResults scans;

    @BeforeAll
    static void referenceData() {
        ADMIN.update("""
                insert into core.admin_unit (admin_unit_code, level, name_vi, valid_from) values
                  ('IT-IMP-1', 'COMMUNE', 'Phường Bến Thành', date '2025-07-01')
                on conflict do nothing""");
        ADMIN.update("""
                insert into core.code_list (list_code, name_vi, name_en, is_statutory, owner_module)
                values ('JOB_HAZARD_CATEGORY', 'Nghề nặng nhọc, độc hại', 'Heavy / hazardous jobs', true, 'core')
                on conflict do nothing""");
        ADMIN.update("""
                insert into core.code_value (tenant_id, list_code, value_code, label_vi, label_en)
                values (sys.global_tenant_id(), 'JOB_HAZARD_CATEGORY', 'IV', 'Loại IV', 'Category IV')
                on conflict do nothing""");
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private byte[] template(TestUser user, String type, String lang) throws Exception {
        return mvc.perform(get("/api/v1/core/imports/types/" + type + "/template").param("lang", lang).with(as(user)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    }

    private byte[] filled(TestUser user, String type, List<List<String>> rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(template(user, type, "vi")));
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.getSheet("DATA");
            for (int r = 0; r < rows.size(); r++) {
                Row row = sheet.createRow(r + 1);
                for (int c = 0; c < rows.get(r).size(); c++) {
                    row.createCell(c).setCellValue(rows.get(r).get(c));
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    private UUID validated(TestUser user, String type, byte[] content, String mode, String asOf, String expected)
            throws Exception {
        var req = multipart("/api/v1/core/imports/jobs").file(new MockMultipartFile("file", "f.xlsx",
                "application/octet-stream", content)).param("importType", type);
        if (mode != null) {
            req.param("mode", mode).param("asOfDate", asOf);
        }
        String body = mvc.perform(req.with(as(user))).andExpect(status().isAccepted()).andReturn().getResponse()
                .getContentAsString();
        UUID job = UUID.fromString(JsonPath.read(body, "$.id"));
        DocumentIT.scanned(scans, user.tenantId(), UUID.fromString(JsonPath.read(body, "$.fileDocumentId")), 1, "CLEAN");
        await(user, job, expected);
        return job;
    }

    private void await(TestUser user, UUID job, String expected) throws Exception {
        String last = null;
        for (int i = 0; i < 200; i++) {
            String body = mvc.perform(get("/api/v1/core/imports/jobs/" + job).with(as(user)))
                    .andReturn().getResponse().getContentAsString();
            last = JsonPath.read(body, "$.status");
            if (expected.equals(last)) {
                return;
            }
            if ("FAILED".equals(last)) {
                throw new AssertionError("Job failed: " + JsonPath.read(body, "$.failureReason"));
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Job " + job + " stayed " + last + ", expected " + expected);
    }

    private ResultActions action(TestUser user, UUID job, String action) throws Exception {
        return mvc.perform(post("/api/v1/core/imports/jobs/" + job + "/" + action).with(as(user)));
    }

    private void commit(TestUser user, UUID job) throws Exception {
        action(user, job, "commit").andExpect(status().isAccepted());
        await(user, job, "COMMITTED");
    }

    private ResultActions errors(TestUser user, UUID job) throws Exception {
        return mvc.perform(get("/api/v1/core/imports/jobs/" + job + "/rows").param("status", "ERROR").with(as(user)));
    }

    // -------------------------------------------------------------------------------------------------- tests

    @Test
    void everyCatalogueTypeHasATemplateWithItsListsAndLabelsInBothLanguages() throws Exception {
        UUID tenant = FIX.tenant("imp-cat-tpl");
        TestUser owner = FIX.owner(tenant);
        FIX.legalEntity(tenant, "LE1");
        mvc.perform(get("/api/v1/core/imports/types").with(as(owner)))
                .andExpect(jsonPath("$[*].code").value(Matchers.hasItems("CORE_LOCATION", "CORE_JOB_TITLE",
                        "CORE_GRADE", "CORE_ORG_UNIT", "CORE_COST_CENTRE")))
                .andExpect(jsonPath("$[?(@.code == 'CORE_LOCATION')].openingBalance").value(Matchers.hasItem(true)))
                .andExpect(jsonPath("$[?(@.code == 'CORE_GRADE')].businessKey[*]")
                        .value(Matchers.contains("grade_structure", "code")));
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(template(owner, "CORE_LOCATION", "vi")))) {
            Row header = wb.getSheet("DATA").getRow(0);
            assertThat(header.getCell(1).getStringCellValue()).isEqualTo("Mã địa điểm *");
            assertThat(header.getCell(3).getStringCellValue()).isEqualTo("Loại địa điểm *");
            assertThat(wb.getSheet("_meta").getRow(0).getCell(1).getStringCellValue()).isEqualTo("CORE_LOCATION");
            List<String> lists = new java.util.ArrayList<>();
            wb.getSheet("_lists").forEach(r -> r.forEach(c -> lists.add(c.getStringCellValue())));
            assertThat(lists).contains("LE1 - Pháp nhân LE1", "BRANCH - Chi nhánh");
        }
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(template(owner, "CORE_JOB_TITLE", "en")))) {
            assertThat(wb.getSheet("DATA").getRow(0).getCell(6).getStringCellValue())
                    .isEqualTo("Heavy / hazardous category");
            assertThat(wb.getSheet("INSTRUCTIONS")).isNotNull();
        }
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(template(owner, "CORE_GRADE", "vi")))) {
            assertThat(wb.getSheet("DATA").getRow(0).getCell(3).getStringCellValue()).isEqualTo("Thứ tự *");
        }
        TestUser nobody = FIX.user(tenant, "nobody@test.local");
        mvc.perform(get("/api/v1/core/imports/types/CORE_GRADE/template").with(as(nobody)))
                .andExpect(status().isForbidden());
    }

    @Test
    void everyRegisteredImportTypeDownloadsAStampedTemplateInBothLanguages() throws Exception {
        UUID tenant = FIX.tenant("imp-all-tpl");
        FIX.legalEntity(tenant, "LE1");
        TestUser all = FIX.user(tenant, "all@test.local");
        List<String> permissions = ADMIN.queryForList("select permission_code from core.permission where is_active",
                String.class);
        FIX.assign(all, FIX.role(tenant, "ALL", false, permissions.toArray(String[]::new)), "TENANT", List.of(), true,
                TestFixtures.EPOCH, null);
        String body = mvc.perform(get("/api/v1/core/imports/types").with(as(all))).andReturn().getResponse()
                .getContentAsString();
        List<String> codes = JsonPath.read(body, "$[*].code");
        assertThat(codes).contains("CORE_LOCATION", "CORE_JOB_TITLE", "CORE_GRADE", "CORE_ORG_UNIT",
                "CORE_COST_CENTRE");
        for (String code : codes) {
            List<String> required = JsonPath.read(body, "$[?(@.code == '" + code + "')].columns[?(@.required == true)].headerVi");
            for (String lang : List.of("vi", "en")) {
                try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(template(all, code, lang)))) {
                    assertThat(wb.getSheet("DATA")).as(code + " " + lang).isNotNull();
                    assertThat(wb.getSheet("_meta").getRow(0).getCell(1).getStringCellValue()).isEqualTo(code);
                    assertThat(wb.getSheet("vi".equals(lang) ? "HUONG_DAN" : "INSTRUCTIONS")).as(code).isNotNull();
                    if ("vi".equals(lang) && !required.isEmpty()) {
                        List<String> headers = new java.util.ArrayList<>();
                        wb.getSheet("DATA").getRow(0).forEach(c -> headers.add(c.getStringCellValue()));
                        assertThat(headers).as(code).contains(required.getFirst() + " *");
                    }
                }
            }
        }
    }

    @Test
    void locationsAreCheckedCreatedVersionedAndRolledBack() throws Exception {
        UUID tenant = FIX.tenant("imp-loc");
        TestUser owner = FIX.owner(tenant);
        FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        FIX.location(tenant, le2, "OTHER");

        UUID bad = validated(owner, "CORE_LOCATION", filled(owner, "CORE_LOCATION", List.of(
                List.of("LE1", "HCM01", "Chi nhánh HCM", "Chi nhánh", "IT-NOPE", "", "", "", "01/01/2026"),
                List.of("LE1", "HCM02", "Kho HCM", "Nhà máy", "IT-IMP-1", "", "", "0101234567", "01/01/2026"),
                List.of("LE1", "OTHER", "Đổi pháp nhân", "BRANCH", "", "", "", "", "01/01/2026"),
                List.of("LE1", "HCM03", "Cửa hàng", "kiosk", "", "", "", "", "01/01/2026"))), null, null, "VALIDATED");
        errors(owner, bad)
                .andExpect(jsonPath("$[0].messages[0].code").value("unknown-admin-unit"))
                .andExpect(jsonPath("$[1].messages[0].code").value("invalid-dependent-tax-code"))
                .andExpect(jsonPath("$[2].messages[0].code").value("legal-entity-immutable"))
                .andExpect(jsonPath("$[3].messages[0].code").value("not-found"));
        action(owner, bad, "commit").andExpect(jsonPath("$.code").value("job-has-errors"));

        UUID ok = validated(owner, "CORE_LOCATION", filled(owner, "CORE_LOCATION", List.of(
                List.of("LE1 - Pháp nhân LE1", "HCM01", "Chi nhánh HCM", "BRANCH - Chi nhánh", "IT-IMP-1", "1 Lê Lợi",
                        "Không", "0101234567-001", "01/01/2026"),
                List.of("LE1", "HN01", "Trụ sở", "Trụ sở chính", "", "", "Có", "", ""))), null, null, "VALIDATED");
        commit(owner, ok);
        Map<String, Object> hcm = ADMIN.queryForMap("""
                select l.legal_entity_id, v.valid_from::text as valid_from, v.location_type, v.admin_unit_code,
                       v.dependent_tax_code, v.is_remote_area
                  from core.location l join core.location_version v on v.location_id = l.id
                 where l.tenant_id = ? and l.code = 'HCM01'""", tenant);
        assertThat(hcm).containsEntry("valid_from", "2026-01-01").containsEntry("location_type", "BRANCH")
                .containsEntry("admin_unit_code", "IT-IMP-1").containsEntry("dependent_tax_code", "0101234567-001")
                .containsEntry("is_remote_area", false);
        assertThat(ADMIN.queryForObject("select v.is_remote_area from core.location l join core.location_version v on v.location_id = l.id where l.tenant_id = ? and l.code = 'HN01'",
                Boolean.class, tenant)).isTrue();

        // the same code later: a new version from the row's date, the earlier one ends the day before
        UUID moved = validated(owner, "CORE_LOCATION", filled(owner, "CORE_LOCATION", List.of(
                List.of("LE1", "HCM01", "Chi nhánh Sài Gòn", "BRANCH", "IT-IMP-1", "9 Nguyễn Huệ", "", "", "01/07/2026"))),
                null, null, "VALIDATED");
        mvc.perform(get("/api/v1/core/imports/jobs/" + moved).with(as(owner))).andExpect(jsonPath("$.warningCount").value(1));
        commit(owner, moved);
        assertThat(ADMIN.queryForList("""
                select v.name || ':' || v.valid_from || ':' || coalesce(v.valid_to::text, '') from core.location l
                  join core.location_version v on v.location_id = l.id where l.tenant_id = ? and l.code = 'HCM01'
                 order by v.valid_from""", String.class, tenant))
                .containsExactly("Chi nhánh HCM:2026-01-01:2026-07-01", "Chi nhánh Sài Gòn:2026-07-01:");
        action(owner, moved, "rollback").andExpect(jsonPath("$.code").value("rollback-blocked"));

        // a job that only created locations can be undone while nothing uses them
        UUID third = validated(owner, "CORE_LOCATION", filled(owner, "CORE_LOCATION", List.of(
                List.of("LE1", "DN01", "Đà Nẵng", "STORE", "", "", "", "", ""))), null, null, "VALIDATED");
        commit(owner, third);
        action(owner, third, "rollback").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROLLED_BACK"));
        assertThat(ADMIN.queryForObject("select count(*) from core.location where tenant_id = ? and code = 'DN01'",
                Integer.class, tenant)).isZero();
    }

    @Test
    void jobTitlesResolveFamilyHazardCategoryAndGradeRange() throws Exception {
        UUID tenant = FIX.tenant("imp-jt");
        TestUser owner = FIX.owner(tenant);
        ADMIN.update("insert into core.job_family (tenant_id, id, code, name_vi) values (?, ?, 'KT', 'Kỹ thuật')",
                tenant, Ids.newId());
        UUID structure = Ids.newId();
        ADMIN.update("insert into core.grade_structure (tenant_id, id, code, name) values (?, ?, 'CV', 'Chuyên viên')",
                tenant, structure);
        ADMIN.update("""
                insert into core.grade (tenant_id, id, grade_structure_id, code, name, rank_order) values
                  (?, ?, ?, 'B1', 'Bậc 1', 1), (?, ?, ?, 'B2', 'Bậc 2', 2)""",
                tenant, Ids.newId(), structure, tenant, Ids.newId(), structure);

        UUID bad = validated(owner, "CORE_JOB_TITLE", filled(owner, "CORE_JOB_TITLE", List.of(
                List.of("KS", "Kỹ sư", "", "", "", "", "Loại IX"),
                List.of("TH", "Thợ hàn", "", "", "", "", "", "CV", "B2", "B1"),
                List.of("LX", "Lái xe", "", "", "", "", "", "CV", "B1", ""))), null, null, "VALIDATED");
        errors(owner, bad)
                .andExpect(jsonPath("$[0].messages[0].code").value("not-found"))
                .andExpect(jsonPath("$[1].messages[0].code").value("invalid-grade-range"))
                .andExpect(jsonPath("$[2].messages[0].code").value("invalid-grade-range"));

        UUID ok = validated(owner, "CORE_JOB_TITLE", filled(owner, "CORE_JOB_TITLE", List.of(
                List.of("TH", "Thợ hàn", "Welder", "ky thuat", "Hàn kết cấu", "7212", "Loại IV", "Chuyên viên", "B1",
                        "b2", "Có"),
                List.of("KT01", "Kế toán", "", "", "", "", "", "", "", "", "Không"))), null, null, "VALIDATED");
        commit(owner, ok);
        Map<String, Object> welder = ADMIN.queryForMap("""
                select f.code as family, j.hazardous_category, j.occupation_code, lo.code as lo, hi.code as hi, j.is_active
                  from core.job_title j left join core.job_family f on f.id = j.job_family_id
                  left join core.grade lo on lo.id = j.default_grade_min_id left join core.grade hi on hi.id = j.default_grade_max_id
                 where j.tenant_id = ? and j.code = 'TH'""", tenant);
        assertThat(welder).containsEntry("family", "KT").containsEntry("hazardous_category", "IV")
                .containsEntry("occupation_code", "7212").containsEntry("lo", "B1").containsEntry("hi", "B2")
                .containsEntry("is_active", true);
        assertThat(ADMIN.queryForObject("select is_active from core.job_title where tenant_id = ? and code = 'KT01'",
                Boolean.class, tenant)).isFalse();

        // re-importing updates; a user without the catalogue permission gets row errors, not a half-done commit
        UUID again = validated(owner, "CORE_JOB_TITLE", filled(owner, "CORE_JOB_TITLE", List.of(
                List.of("TH", "Thợ hàn bậc cao"))), null, null, "VALIDATED");
        commit(owner, again);
        assertThat(ADMIN.queryForObject("select name_vi from core.job_title where tenant_id = ? and code = 'TH'",
                String.class, tenant)).isEqualTo("Thợ hàn bậc cao");
        TestUser importer = FIX.user(tenant, "importer@test.local");
        FIX.assign(importer, FIX.role(tenant, "IMP", false, "core.import.run"), "TENANT", List.of(), true,
                TestFixtures.EPOCH, null);
        UUID denied = validated(importer, "CORE_JOB_TITLE", filled(importer, "CORE_JOB_TITLE", List.of(
                List.of("NEW", "Mới"))), null, null, "VALIDATED");
        errors(importer, denied).andExpect(jsonPath("$[0].messages[0].code").value("forbidden"));
    }

    @Test
    void gradesKeepRanksUniqueAndLoadAsOpeningBalanceFromTheGoLiveDate() throws Exception {
        UUID tenant = FIX.tenant("imp-gr");
        TestUser owner = FIX.owner(tenant);
        UUID structure = Ids.newId();
        ADMIN.update("insert into core.grade_structure (tenant_id, id, code, name) values (?, ?, 'QL', 'Quản lý')",
                tenant, structure);
        ADMIN.update("insert into core.grade (tenant_id, id, grade_structure_id, code, name, rank_order) values (?, ?, ?, 'M1', 'Quản lý 1', 1)",
                tenant, Ids.newId(), structure);

        UUID bad = validated(owner, "CORE_GRADE", filled(owner, "CORE_GRADE", List.of(
                List.of("QL", "M2", "Quản lý 2", "1"),
                List.of("QL", "M3", "Quản lý 3", "3"),
                List.of("Quản lý", "M4", "Quản lý 4", "3"),
                List.of("QL", "M5", "Quản lý 5", "5", "01/01/2026", "01/01/2025"),
                List.of("XX", "M6", "Quản lý 6", "6"))), null, null, "VALIDATED");
        errors(owner, bad)
                .andExpect(jsonPath("$[0].rowNo").value(2))
                .andExpect(jsonPath("$[0].messages[0].code").value("grade-rank-taken"))
                .andExpect(jsonPath("$[1].rowNo").value(4))
                .andExpect(jsonPath("$[1].messages[0].code").value("grade-rank-taken"))
                .andExpect(jsonPath("$[2].messages[0].code").value("invalid-period"))
                .andExpect(jsonPath("$[3].messages[0].code").value("not-found"));

        UUID ob = validated(owner, "CORE_GRADE", filled(owner, "CORE_GRADE", List.of(
                List.of("QL", "M1", "Quản lý bậc 1", "1"),
                List.of("QL", "M2", "Quản lý 2", "2"),
                List.of("QL", "M3", "Quản lý 3", "3", "", "", "Không"))), "OPENING_BALANCE", "2026-07-01", "RECONCILED");
        mvc.perform(get("/api/v1/core/imports/jobs/" + ob).with(as(owner)))
                .andExpect(jsonPath("$.reconciliation").isArray());
        action(owner, ob, "commit").andExpect(jsonPath("$.code").value("job-not-committable"));
        action(owner, ob, "sign-off").andExpect(jsonPath("$.status").value("SIGNED_OFF"));
        commit(owner, ob);
        assertThat(ADMIN.queryForList("""
                select code || ':' || name || ':' || valid_from || ':' || is_active from core.grade
                 where tenant_id = ? order by rank_order""", String.class, tenant))
                .containsExactly("M1:Quản lý bậc 1:1900-01-01:true", "M2:Quản lý 2:2026-07-01:true",
                        "M3:Quản lý 3:2026-07-01:false");
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'IMPORT_CHUNK'
                   and correlation_id = ?""", Integer.class, tenant, ob.toString())).isEqualTo(1);
        action(owner, ob, "rollback").andExpect(jsonPath("$.code").value("rollback-blocked"));
    }
}
