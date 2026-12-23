package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestObjectStorage;

/** HR decisions (BR-PPL-130, US-PPL-057/058): register, paper signing, cancel / re-issue, templates. */
class DecisionIT extends ContractTestBase {

    String issue(World w, String type, String effective) throws Exception {
        return postJson(w.hr(), "/api/v1/people/decisions", "{\"employmentId\":\"" + w.emp().employmentId()
                + "\",\"decisionTypeCode\":\"" + type + "\",\"effectiveDate\":\"" + effective
                + "\",\"signatoryName\":\"Lê Văn Giám\",\"signatoryTitle\":\"Giám đốc\"}")
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void decisionsAreIssuedSignedOnPaperCancelledWithTheirNumberAndReissued() throws Exception {
        World w = world("dec-register");
        postJson(w.hr(), "/api/v1/people/decisions", "{\"employmentId\":\"" + w.emp().employmentId()
                + "\",\"decisionTypeCode\":\"REWARD\",\"effectiveDate\":\"2026-01-05\"}")
                .andExpect(jsonPath("$.code").value("invalid-decision-type"));
        String first = issue(w, "TRANSFER", "2026-01-05");
        assertThat(JsonPath.<String>read(first, "$.decisionNo")).isEqualTo("001/2026/QĐ-LE");
        assertThat(JsonPath.<String>read(first, "$.status")).isEqualTo("APPROVED");
        UUID d1 = id(first);

        mvc.perform(multipart("/api/v1/people/decisions/" + d1 + "/sign")
                        .file(new MockMultipartFile("file", "qd.pdf", "application/pdf", PDF))
                        .param("signDate", "2026-01-04").param("version", "0").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SIGNED"))
                .andExpect(jsonPath("$.signDate").value("2026-01-04"))
                .andExpect(jsonPath("$.documentId").isString());
        assertThat(ADMIN.queryForObject("select owner_entity_type from core.document where tenant_id = ? and owner_entity_id = ?",
                String.class, w.tenant(), d1)).isEqualTo("hr.decision");

        // re-issue: the old decision is cancelled and keeps its number, the new one gets the next number
        String second = postJson(w.hr(), "/api/v1/people/decisions/" + d1 + "/reissue",
                "{\"effectiveDate\":\"2026-02-01\",\"version\":1}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.decisionNo").value("002/2026/QĐ-LE"))
                .andExpect(jsonPath("$.decisionTypeCode").value("TRANSFER"))
                .andExpect(jsonPath("$.signatoryName").value("Lê Văn Giám"))
                .andExpect(jsonPath("$.replacesDecisionId").value(d1.toString()))
                .andReturn().getResponse().getContentAsString();
        mvc.perform(get("/api/v1/people/decisions/" + d1).with(as(w.hr())))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.decisionNo").value("001/2026/QĐ-LE"))
                .andExpect(jsonPath("$.replacedByDecisionId").value(id(second).toString()));
        postJson(w.hr(), "/api/v1/people/decisions/" + d1 + "/cancel", "{\"version\":2}")
                .andExpect(jsonPath("$.code").value("invalid-status-transition"));
        postJson(w.hr(), "/api/v1/people/decisions/" + id(second) + "/cancel", "{\"version\":0}")
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        mvc.perform(get("/api/v1/people/employments/" + w.emp().employmentId() + "/decisions").with(as(w.hr())))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].decisionNo").value("002/2026/QĐ-LE"));
    }

    /** BR-PPL-130 legal basis (review 2026-12-07 Q11): catalogue per type HR can edit, copied and editable per decision. */
    @Test
    void theLegalBasisComesFromTheEditableCatalogueAndIsEditableUntilSigned() throws Exception {
        World w = world("dec-basis");
        String catalogue = mvc.perform(get("/api/v1/people/decision-legal-bases").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(15))   // + Dev1 ppl-p2: SECONDMENT, CONCURRENT_POSITION, REORG, GRADE_STEP
                .andExpect(jsonPath("$[?(@.decisionTypeCode == 'TRANSFER')].builtIn").value(true))
                .andExpect(jsonPath("$[?(@.decisionTypeCode == 'TRANSFER')].verifyLegal").value(true))
                .andReturn().getResponse().getContentAsString();
        String transferDefault = JsonPath.<List<String>>read(catalogue,
                "$[?(@.decisionTypeCode == 'TRANSFER')].legalBasis").getFirst();
        assertThat(transferDefault).contains("45/2019/QH14").contains("nhu cầu sản xuất");

        // a decision copies the catalogue text of its type
        String first = issue(w, "TRANSFER", "2026-01-05");
        assertThat(JsonPath.<String>read(first, "$.legalBasis")).isEqualTo(transferDefault);

        // HR edits the type's text (tenant-wide); a user scoped to one legal entity may not
        TestUser leAdmin = PPL.userWith(w.tenant(), "LEGAL_ENTITY", List.of(w.le()), PeoplePermissions.DECISION_VIEW,
                PeoplePermissions.DECISION_UPDATE);
        mvc.perform(put("/api/v1/people/decision-legal-bases/TRANSFER").with(as(leAdmin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"legalBasis\":\"Căn cứ X;\"}"))
                .andExpect(status().isForbidden());
        String tenantText = "Căn cứ Bộ luật Lao động;\\nCăn cứ Quy chế điều chuyển nội bộ của Công ty;";
        mvc.perform(put("/api/v1/people/decision-legal-bases/TRANSFER").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"legalBasis\":\"" + tenantText + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.builtIn").value(false))
                .andExpect(jsonPath("$.version").value(0));
        mvc.perform(put("/api/v1/people/decision-legal-bases/TRANSFER").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"legalBasis\":\"x\",\"version\":7}"))
                .andExpect(status().isConflict());
        mvc.perform(put("/api/v1/people/decision-legal-bases/REWARD").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"legalBasis\":\"x\"}"))
                .andExpect(jsonPath("$.code").value("invalid-decision-type"));
        String second = issue(w, "TRANSFER", "2026-02-01");
        assertThat(JsonPath.<String>read(second, "$.legalBasis")).contains("Quy chế điều chuyển nội bộ");
        // the first decision keeps the text it was issued with
        mvc.perform(get("/api/v1/people/decisions/" + id(first)).with(as(w.hr())))
                .andExpect(jsonPath("$.legalBasis").value(transferDefault));

        // explicit text on issue; per-decision edit until signed
        String third = postJson(w.hr(), "/api/v1/people/decisions", "{\"employmentId\":\"" + w.emp().employmentId()
                + "\",\"decisionTypeCode\":\"SALARY_CHANGE\",\"effectiveDate\":\"2026-03-01\","
                + "\"legalBasis\":\"Căn cứ thỏa thuận riêng;\"}").andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(third, "$.legalBasis")).isEqualTo("Căn cứ thỏa thuận riêng;");
        UUID d3 = id(third);
        mvc.perform(put("/api/v1/people/decisions/" + d3 + "/legal-basis").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"legalBasis\":\"  Căn cứ đã sửa;  \",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.legalBasis").value("Căn cứ đã sửa;"))
                .andExpect(jsonPath("$.version").value(1));
        mvc.perform(put("/api/v1/people/decisions/" + d3 + "/legal-basis").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"legalBasis\":\"stale\",\"version\":0}"))
                .andExpect(status().isConflict());
        mvc.perform(multipart("/api/v1/people/decisions/" + d3 + "/sign")
                        .file(new MockMultipartFile("file", "qd.pdf", "application/pdf", PDF))
                        .param("signDate", "2026-02-27").param("version", "1").with(as(w.hr())))
                .andExpect(status().isOk());
        mvc.perform(put("/api/v1/people/decisions/" + d3 + "/legal-basis").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"legalBasis\":\"late\",\"version\":2}"))
                .andExpect(jsonPath("$.code").value("invalid-status-transition"));
        // a re-issue keeps the replaced decision's text
        postJson(w.hr(), "/api/v1/people/decisions/" + d3 + "/reissue", "{\"version\":2}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.legalBasis").value("Căn cứ đã sửa;"));

        // reset to the built-in default
        mvc.perform(delete("/api/v1/people/decision-legal-bases/TRANSFER").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.builtIn").value(true))
                .andExpect(jsonPath("$.legalBasis").value(transferDefault));
        // the catalogue is per tenant
        World x = world("dec-basis-x");
        mvc.perform(get("/api/v1/people/decision-legal-bases").with(as(x.hr())))
                .andExpect(jsonPath("$[?(@.decisionTypeCode == 'TRANSFER')].builtIn").value(true));
    }

    @Test
    void decisionsFollowTheEmployeesScope() throws Exception {
        World w = world("dec-scope");
        UUID d = id(issue(w, "SALARY_CHANGE", "2026-01-05"));
        OrgUnit other = FIX.orgUnit(w.tenant(), "OTHER", null, w.le(), null, TestFixtures.EPOCH, null);
        TestUser outsider = PPL.userWith(w.tenant(), "ORG_UNIT", List.of(other.id()), PeoplePermissions.DECISION_VIEW,
                PeoplePermissions.DECISION_CREATE, PeoplePermissions.DECISION_UPDATE);
        mvc.perform(get("/api/v1/people/decisions/" + d).with(as(outsider))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/people/employments/" + w.emp().employmentId() + "/decisions").with(as(outsider)))
                .andExpect(status().isNotFound());
        postJson(outsider, "/api/v1/people/decisions/" + d + "/cancel", "{\"version\":0}")
                .andExpect(status().isNotFound());
        TestUser viewer = PPL.userWith(w.tenant(), "ORG_UNIT", List.of(w.unit().id()), PeoplePermissions.DECISION_VIEW);
        mvc.perform(get("/api/v1/people/decisions/" + d).with(as(viewer))).andExpect(status().isOk());
        postJson(viewer, "/api/v1/people/decisions/" + d + "/cancel", "{\"version\":0}")
                .andExpect(status().isForbidden());
        World x = world("dec-scope-x");
        mvc.perform(get("/api/v1/people/decisions/" + d).with(as(x.hr()))).andExpect(status().isNotFound());
    }

    @Test
    void aSuspensionDecisionIsGeneratedFromItsBilingualTemplate() throws Exception {
        World w = world("dec-template");
        UUID c = signedContract(w, w.emp().employmentId(), "{\"contractTypeCode\":\"INDEFINITE\",\"startDate\":\"2025-01-01\"}");
        String s = postJson(w.hr(), "/api/v1/people/contracts/" + c + "/suspensions",
                "{\"reasonCode\":\"MILITARY_SERVICE\",\"validFrom\":\"2025-06-01\",\"plannedEndDate\":\"2027-05-31\","
                        + "\"signatoryName\":\"Lê Văn Giám\",\"signatoryTitle\":\"Giám đốc\"}")
                .andReturn().getResponse().getContentAsString();
        UUID decision = UUID.fromString(JsonPath.read(s, "$.decisionId"));

        mvc.perform(get("/api/v1/core/document-template-definitions").with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.code == 'HR_DECISION_CONTRACT_SUSPENSION')].purpose").value("DECISION"))
                .andExpect(jsonPath("$[?(@.code == 'HR_DECISION_RETIREMENT')].purpose").value("DECISION"));
        UUID template = id(mvc.perform(post("/api/v1/core/document-templates").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"HR_DECISION_CONTRACT_SUSPENSION\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        String html = """
                <html><body><h1>{{decision.type_vi}} số {{decision.no}}</h1><p>{{decision.type_en}}</p>
                <p>Ông/bà {{employee.full_name}} ({{employee.no}}), hợp đồng {{contract.no}}</p>
                <p>Lý do: {{suspension.reason_vi}} / {{suspension.reason_en}}, từ {{suspension.from}} đến {{suspension.to}}</p>
                <p style="white-space: pre-line">{{decision.legal_basis}}</p>
                <p>{{signatory.title}} {{signatory.name}}</p></body></html>""";
        String uploaded = mvc.perform(multipart("/api/v1/core/document-templates/" + template + "/versions")
                        .file(new MockMultipartFile("file", "qd.html", "text/html", html.getBytes(StandardCharsets.UTF_8)))
                        .param("validFrom", "2025-01-01").with(as(w.hr())))
                .andReturn().getResponse().getContentAsString();
        UUID version = UUID.fromString(JsonPath.read(uploaded, "$.versions[0].id"));
        mvc.perform(post("/api/v1/core/document-templates/" + template + "/versions/" + version + "/publish")
                .with(as(w.hr()))).andExpect(status().isOk());

        String generated = mvc.perform(post("/api/v1/people/decisions/" + decision + "/document").with(as(w.hr())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID doc = UUID.fromString(JsonPath.read(generated, "$.documentId"));
        Map<String, Object> row = ADMIN.queryForMap("""
                select d.owner_entity_type, dv.object_key from core.document d
                  join core.document_version dv on dv.tenant_id = d.tenant_id and dv.document_id = d.id
                 where d.tenant_id = ? and d.id = ?""", w.tenant(), doc);
        assertThat(row).containsEntry("owner_entity_type", "hr.decision");
        byte[] pdf = new TestObjectStorage().get(w.tenant(), (String) row.get("object_key"));
        try (PDDocument d = Loader.loadPDF(pdf)) {
            String text = new PDFTextStripper().getText(d).replaceAll("\\R", "");
            assertThat(text).contains("Quyết định tạm hoãn thực hiện hợp đồng lao động").contains("001/2025/QĐ-LE")
                    .contains("Nguyễn An").contains("Thực hiện nghĩa vụ quân sự").contains("01/06/2025")
                    .contains("Căn cứ Bộ luật Lao động số 45/2019/QH14").contains("lý do tạm hoãn")
                    .contains("31/05/2027").contains("001/2025/HĐLĐ-LE");
        }
    }

    @Test
    void aProbationResultDecisionPrintsTheResultStoredOnTheContract() throws Exception {
        World w = world("dec-probation");
        UUID c = signedContract(w, w.emp().employmentId(), "{\"contractTypeCode\":\"DEFINITE\",\"startDate\":\"2025-01-01\","
                + "\"endDate\":\"2025-12-31\",\"probationDays\":30,\"probationLevelCode\":\"INTERMEDIATE\"}");
        String r = postJson(w.hr(), "/api/v1/people/contracts/" + c + "/probation-result",
                "{\"result\":\"PASS\",\"resultDate\":\"2025-01-28\",\"signatoryName\":\"Lê Văn Giám\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID decision = UUID.fromString(JsonPath.read(r, "$.decisionId"));
        assertThat(ADMIN.queryForObject("select probation_result_decision_id from hr.contract where id = ?", UUID.class, c))
                .isEqualTo(decision);

        UUID template = id(mvc.perform(post("/api/v1/core/document-templates").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"HR_DECISION_PROBATION_RESULT\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        String html = "<html><body><h1>{{decision.no}}</h1><p>{{contract.no}} {{probation.end_date}}</p>"
                + "<p>{{probation.result_vi}} / {{probation.result_en}}</p></body></html>";
        String uploaded = mvc.perform(multipart("/api/v1/core/document-templates/" + template + "/versions")
                        .file(new MockMultipartFile("file", "qd.html", "text/html", html.getBytes(StandardCharsets.UTF_8)))
                        .param("validFrom", "2025-01-01").with(as(w.hr())))
                .andReturn().getResponse().getContentAsString();
        UUID version = UUID.fromString(JsonPath.read(uploaded, "$.versions[0].id"));
        mvc.perform(post("/api/v1/core/document-templates/" + template + "/versions/" + version + "/publish")
                .with(as(w.hr()))).andExpect(status().isOk());
        String generated = mvc.perform(post("/api/v1/people/decisions/" + decision + "/document").with(as(w.hr())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String key = ADMIN.queryForObject("""
                select dv.object_key from core.document_version dv where dv.tenant_id = ? and dv.document_id = ?""",
                String.class, w.tenant(), UUID.fromString(JsonPath.read(generated, "$.documentId")));
        try (PDDocument d = Loader.loadPDF(new TestObjectStorage().get(w.tenant(), key))) {
            String text = new PDFTextStripper().getText(d).replaceAll("\\R", "");
            assertThat(text).contains("001/2025/HĐLĐ-LE").contains("30/01/2025").contains("Đạt").contains("Passed");
        }
    }
}
