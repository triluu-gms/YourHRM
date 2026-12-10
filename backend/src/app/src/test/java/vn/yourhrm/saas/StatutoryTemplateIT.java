package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_APPROVER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_AUTHOR;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_PUBLISHER;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.api.StatutoryTemplates;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Statutory templates (BR-SAAS-052 / 062, US-SAAS-050 / 051): versions of a state form drafted, approved by another
 * operator and published from the back-office without a release, chosen by reporting period (a new version closes
 * the previous one), immutable once approved; XML validated against the version's XSD with every error by element
 * and line; XLSX forms filled from the field mapping with a per-field error report.
 */
class StatutoryTemplateIT extends IntegrationTest {

    static final String BASE = "/api/v1/platform/statutory-templates";
    static final String XSD = """
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
              <xs:element name="ToKhai"><xs:complexType><xs:sequence>
                <xs:element name="mst" type="xs:string"/>
                <xs:element name="tongThue" type="xs:decimal"/>
              </xs:sequence></xs:complexType></xs:element>
            </xs:schema>""";

    final UUID author = Ids.newId();
    final UUID approver = Ids.newId();
    final UUID publisher = Ids.newId();

    @Autowired
    StatutoryTemplates templates;

    String create(String form, String version, String format, String from, String xsd, String fields)
            throws Exception {
        String body = """
                {"formCode":"%s","templateVersion":"%s","ownerModule":"pay","titleVi":"Tờ khai thử","titleEn":"Test
                 return","outputFormat":"%s","validFrom":"%s","fields":%s,"xsd":%s,
                 "legalReferences":[{"doc":"80/2021/TT-BTC"}]}""".formatted(form, version, format, from, fields,
                xsd == null ? "null" : "\"" + xsd.replace("\"", "\\\"").replace("\n", "\\n") + "\"");
        String res = mvc.perform(post(BASE).with(asOperator(author, LEGAL_AUTHOR))
                        .contentType(MediaType.APPLICATION_JSON).content(body.replace("\n", " ")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("DRAFT"))
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(res, "$.id");
    }

    void approveAndPublish(String id) throws Exception {
        mvc.perform(post(BASE + "/" + id + "/approve").with(asOperator(approver, LEGAL_APPROVER)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        mvc.perform(post(BASE + "/" + id + "/publish").with(asOperator(publisher, LEGAL_PUBLISHER)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.template.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.template.contentSha256").isNotEmpty());
    }

    @Test
    void versionsArePublishedWithoutAReleaseAndChosenByPeriod() throws Exception {
        String form = "T" + Ids.newId().toString().substring(28).toUpperCase();
        String v1 = create(form, "V1", "XML", "2026-01-01", XSD, "[]");
        // four eyes, and an author cannot approve
        mvc.perform(post(BASE + "/" + v1 + "/approve").with(asOperator(author, LEGAL_APPROVER)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("four-eyes"));
        mvc.perform(post(BASE + "/" + v1 + "/publish").with(asOperator(publisher, LEGAL_PUBLISHER)))
                .andExpect(status().isConflict());
        approveAndPublish(v1);
        // content is immutable once approved
        mvc.perform(put(BASE + "/" + v1).with(asOperator(author, LEGAL_AUTHOR)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"formCode":"%s","templateVersion":"V1","ownerModule":"pay","titleVi":"x","titleEn":"x",
                                 "outputFormat":"XML","validFrom":"2026-01-01","fields":[],"xsd":null}""".formatted(form)))
                .andExpect(status().isConflict());
        assertThatThrownBy(() -> ADMIN.update("update saas.statutory_template set xsd_text = 'x' where id = ?::uuid",
                v1)).hasMessageContaining("immutable");

        // a later version closes the first at its start date
        String v2 = create(form, "V2", "XML", "2027-01-01", XSD.replace("tongThue", "tongThueKhauTru"), "[]");
        approveAndPublish(v2);
        assertThat(ADMIN.queryForObject("select valid_to::text from saas.statutory_template where id = ?::uuid",
                String.class, v1)).isEqualTo("2027-01-01");

        TestUser cb = new PeopleFixtures(ADMIN, FIX).userWith(FIX.tenant("tpl"), "TENANT", List.of(),
                SaasPermissions.STATUTORY_TEMPLATE_VIEW);
        String inForce = "/api/v1/saas/statutory-templates/" + form + "/in-force";
        mvc.perform(get(inForce).param("period", "2026-06-01").with(as(cb))).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value("V1"));
        mvc.perform(get(inForce).param("period", "2027-02-01").with(as(cb))).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value("V2"));
        mvc.perform(get(inForce).param("period", "2025-06-01").with(as(cb))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/saas/statutory-templates").param("formCode", form).with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].xsd").doesNotExist());

        // XSD validation before upload: every error with its element and line
        String validate = "/api/v1/saas/statutory-templates/" + form + "/validate";
        mvc.perform(post(validate).param("period", "2026-06-01").with(as(cb)).contentType(MediaType.APPLICATION_XML)
                        .content("<ToKhai><mst>0101234567</mst><tongThue>12.5</tongThue></ToKhai>"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.checked").value(true))
                .andExpect(jsonPath("$.version").value("V1")).andExpect(jsonPath("$.problems").isEmpty());
        mvc.perform(post(validate).param("period", "2027-06-01").with(as(cb)).contentType(MediaType.APPLICATION_XML)
                        .content("<ToKhai>\n<mst>0101234567</mst>\n<tongThue>abc</tongThue>\n</ToKhai>"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value("V2"))
                .andExpect(jsonPath("$.problems[0].field").value("tongThue"))
                .andExpect(jsonPath("$.problems[0].line").value(3));
        // an external entity is never resolved
        mvc.perform(post(validate).param("period", "2026-06-01").with(as(cb)).contentType(MediaType.APPLICATION_XML)
                        .content("<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                                + "<ToKhai><mst>&e;</mst><tongThue>1</tongThue></ToKhai>"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.problems").isNotEmpty());
    }

    @Test
    void draftsAreCheckedAndFormsFilledFromTheMapping() throws Exception {
        mvc.perform(post(BASE).with(asOperator(author, LEGAL_AUTHOR)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"formCode":"BAD_XSD","templateVersion":"1","ownerModule":"pay","titleVi":"x",
                                 "titleEn":"x","outputFormat":"XML","validFrom":"2026-01-01","fields":[],
                                 "xsd":"<not-a-schema"}"""))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-template"));

        String form = "X" + Ids.newId().toString().substring(28).toUpperCase();
        String id = create(form, "2026", "XLSX", "2026-01-01", null, """
                [{"key":"le.name","labelVi":"Tên đơn vị","labelEn":"Employer","section":"HEADER","type":"TEXT",
                  "required":true},
                 {"key":"name","labelVi":"Họ và tên","labelEn":"Name","section":"ROW","type":"TEXT","required":true,
                  "maxLength":20},
                 {"key":"amount","labelVi":"Số tiền","labelEn":"Amount","section":"ROW","type":"NUMBER",
                  "required":false}]""");
        approveAndPublish(id);
        TenantContext ctx = new TenantContext(FIX.tenant("tpl-fill"), null, null, null, null);
        LocalDate period = LocalDate.of(2026, 6, 1);
        assertThatThrownBy(() -> TenantContext.callWith(ctx, () -> templates.fill(form, period, Map.of(),
                List.of(Map.of("name", "Nguyễn Văn Trường Giang Sơn", "amount", "abc")), "vi")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getMessage()).contains("3 field(s)"));
        StatutoryTemplates.Filled filled = TenantContext.callWith(ctx, () -> templates.fill(form, period,
                Map.of("le.name", "Công ty Ánh Dương"), List.of(Map.of("name", "Lê Thị Hồng", "amount", "1500000")),
                "vi"));
        assertThat(filled.version()).isEqualTo("2026");
        assertThat(filled.sha256()).hasSize(64);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(filled.content()))) {
            assertThat(wb.getSheetAt(0).getRow(1).getCell(0).getStringCellValue())
                    .isEqualTo("Tên đơn vị: Công ty Ánh Dương");
            assertThat(wb.getSheetAt(0).getRow(4).getCell(0).getStringCellValue()).isEqualTo("Lê Thị Hồng");
        }
        assertThat(new String(filled.fileName().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8))
                .endsWith(".xlsx");
    }
}
