package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.MASTER_DATA_APPROVER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.MASTER_DATA_AUTHOR;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SECURITY_OFFICER;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PostgresTestDatabase;

/**
 * Global master-data releases from the operator back-office (US-SAAS-014/015, BR-SAAS-032): draft, Excel upload,
 * validation, diff against Core's store, four-eyes review, publish into Core; every step in the hash-chained
 * platform audit (US-SAAS-019); the back-office console and tenant catalogue (US-SAAS-013).
 */
class MasterDataReleaseIT extends IntegrationTest {

    static final String BASE = "/api/v1/platform/master-data/releases";

    final UUID author = Ids.newId();
    final UUID approver = Ids.newId();

    @Test
    void draftValidateReviewWithFourEyesAndPublishIntoCore() throws Exception {
        String sfx = Long.toString(System.nanoTime() % 100000);
        String prov = "T" + sfx;
        String commune = "C" + sfx;
        String bank = "B" + sfx;
        String draft = """
                {"title":"Admin units %s","effectiveDate":"2026-12-15","noticeVi":"Cập nhật","noticeEn":"Update",
                 "content":{"adminUnits":[
                   {"code":"%s","level":"PROVINCE","nameVi":"Tỉnh thử","validFrom":"2025-07-01"},
                   {"code":"%s","level":"COMMUNE","nameVi":"Xã thử","parentCode":"NOPE","validFrom":"2025-07-01"}],
                  "banks":[{"bankCode":"%s","shortName":"TB","nameVi":"Ngân hàng thử","active":true}]}}"""
                .formatted(sfx, prov, commune, bank);

        mvc.perform(post(BASE).with(asOperator(author, COMMERCIAL_ADMIN)).contentType(MediaType.APPLICATION_JSON)
                .content(draft)).andExpect(status().isForbidden());
        String res = mvc.perform(post(BASE).with(asOperator(author, MASTER_DATA_AUTHOR))
                        .contentType(MediaType.APPLICATION_JSON).content(draft))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("DRAFT"))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(res, "$.id"));

        // the unknown parent is reported; an invalid release cannot be submitted
        mvc.perform(get(BASE + "/" + id + "/validation").with(asOperator(author, MASTER_DATA_AUTHOR)))
                .andExpect(jsonPath("$[0].code").value("unknown-parent"));
        mvc.perform(post(BASE + "/" + id + "/submit").with(asOperator(author, MASTER_DATA_AUTHOR)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("release-invalid"));

        // fixed through the Excel template
        byte[] template = mvc.perform(get(BASE + "/template").with(asOperator(author, MASTER_DATA_AUTHOR)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        byte[] xlsx;
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(template));
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet units = wb.getSheet("ADMIN_UNIT");
            row(units, 1, prov, "PROVINCE", "Tỉnh thử", "Test province", null, "2025-07-01");
            row(units, 2, commune, "COMMUNE", "Xã thử", "Test commune", prov, "2025-07-01");
            row(wb.getSheet("BANK"), 1, bank, null, null, "TB", "Ngân hàng thử", "Test bank", "true");
            wb.write(out);
            xlsx = out.toByteArray();
        }
        mvc.perform(multipart(BASE + "/" + id + "/upload").file(new MockMultipartFile("file", "r.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsx))
                        .with(asOperator(author, MASTER_DATA_AUTHOR)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.itemCounts.ADMIN_UNIT").value(2));
        mvc.perform(get(BASE + "/" + id + "/validation").with(asOperator(author, MASTER_DATA_AUTHOR)))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(BASE + "/" + id + "/diff").with(asOperator(approver, MASTER_DATA_APPROVER)))
                .andExpect(jsonPath("$[?(@.dataset == 'ADMIN_UNIT')].added[0]").value(prov));

        mvc.perform(post(BASE + "/" + id + "/submit").with(asOperator(author, MASTER_DATA_AUTHOR)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_REVIEW"));
        mvc.perform(put(BASE + "/" + id).with(asOperator(author, MASTER_DATA_AUTHOR))
                .contentType(MediaType.APPLICATION_JSON).content(draft)).andExpect(status().isConflict());

        // four eyes: the author may not approve, even holding the approver role
        mvc.perform(post(BASE + "/" + id + "/approve").with(asOperator(author, MASTER_DATA_AUTHOR,
                        MASTER_DATA_APPROVER)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("four-eyes"));
        mvc.perform(post(BASE + "/" + id + "/approve").with(asOperator(approver, MASTER_DATA_APPROVER))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"checked against decision\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        mvc.perform(post(BASE + "/" + id + "/publish").with(asOperator(approver, MASTER_DATA_APPROVER)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.releaseNo").isNumber());

        assertThat(ADMIN.queryForObject("select parent_code from core.admin_unit where admin_unit_code = ?", String.class,
                commune)).isEqualTo(prov);
        assertThat(ADMIN.queryForObject("select count(*) from core.bank where bank_code = ?", Integer.class, bank))
                .isEqualTo(1);
        assertThat(ADMIN.queryForList("""
                select action from saas.platform_audit_event where detail ->> 'release_id' = ? order by id""",
                String.class, id.toString())).containsExactly("masterdata.ReleaseDrafted",
                "masterdata.ReleaseUploaded", "masterdata.ReleaseSubmitted", "masterdata.ReleaseApproved",
                "masterdata.ReleasePublished");

        // the platform audit is hash-chained: sealed rows verify, and a sealed row cannot be changed or deleted
        Thread.sleep(2500);
        JdbcTemplate sealer = sealerConnection();
        assertThat(sealer.queryForObject("select saas.seal_platform_audit()", Integer.class)).isPositive();
        mvc.perform(get("/api/v1/platform/audit/verify").with(asOperator(Ids.newId(), SECURITY_OFFICER)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.firstBroken").doesNotExist());
        mvc.perform(get("/api/v1/platform/audit/events").param("action", "masterdata.ReleasePublished")
                        .with(asOperator(Ids.newId(), SECURITY_OFFICER)))
                .andExpect(jsonPath("$.length()").isNumber());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update(
                "delete from saas.platform_audit_event where detail ->> 'release_id' = ?", id.toString()))
                .hasMessageContaining("cannot be deleted");
    }

    @Test
    void consoleMenuFollowsTheRolesAndTheCatalogueListsTenants() throws Exception {
        UUID tenant = FIX.tenant("md-cat");
        mvc.perform(get("/api/v1/platform/console").with(asOperator(author, MASTER_DATA_AUTHOR)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.menu.length()").value(1))
                .andExpect(jsonPath("$.menu[0].key").value("master-data"));
        mvc.perform(get("/api/v1/platform/console/tenants").with(asOperator(author, MASTER_DATA_AUTHOR)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/platform/console/tenants").param("q", "md-cat")
                        .with(asOperator(author, COMMERCIAL_ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + tenant + "')].openSupportGrants").value(0));
    }

    private static void row(Sheet sheet, int index, String... values) {
        Row r = sheet.createRow(index);
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null) {
                r.createCell(i).setCellValue(values[i]);
            }
        }
    }

    private static JdbcTemplate sealerConnection() {
        var c = PostgresTestDatabase.container();
        JdbcTemplate t = new JdbcTemplate(new SingleConnectionDataSource(c.getJdbcUrl(), c.getUsername(),
                c.getPassword(), true));
        t.execute("set role yhrm_audit_sealer");
        return t;
    }
}
