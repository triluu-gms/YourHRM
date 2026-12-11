package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.CompanyGroupProvisioning;
import vn.yourhrm.core.api.DocumentGeneration;
import vn.yourhrm.core.api.DocumentGeneration.GenerateRequest;
import vn.yourhrm.core.api.DocumentGeneration.Generated;
import vn.yourhrm.core.api.DocumentScanResults;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestHrDocuments;
import vn.yourhrm.support.TestObjectStorage;
import vn.yourhrm.support.TestProcessTypes;

/**
 * Attachments on approval actions (BR-CORE-054), the printable approval trail and its merge fields (BR-CORE-061),
 * and the DOCX fallback of DOCX-to-PDF templates without a converter (BR-CORE-102, Q6).
 */
class WorkflowAttachmentTrailIT extends IntegrationTest {

    static final byte[] PDF = "%PDF-1.4\n%test\n".getBytes(StandardCharsets.US_ASCII);

    @Autowired
    WorkflowService workflow;

    @Autowired
    CompanyGroupProvisioning provisioning;

    @Autowired
    DocumentScanResults scans;

    @Autowired
    DocumentGeneration generation;

    @Autowired
    PlatformTransactionManager txManager;

    @BeforeAll
    static void processTypes() {
        TestProcessTypes.register(ADMIN);
    }

    record World(UUID tenant, UUID le, TestUser owner, TestUser manager, TestUser employee, TestUser hr,
            TestUser outsider, UUID instanceId) {
    }

    private World world(String name) throws Exception {
        UUID tenant = FIX.tenant(name);
        TenantContext.callWith(new TenantContext(tenant, null, null, "t", null), provisioning::provision);
        TestUser owner = FIX.user(tenant, "owner@test.local");
        FIX.assign(owner, ADMIN.queryForObject("select id from core.role where tenant_id = ? and code = 'TENANT_OWNER'",
                UUID.class, tenant), "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID le = FIX.legalEntity(tenant, "LE");
        TestUser manager = FIX.user(tenant, "manager@test.local");
        TestUser employee = FIX.user(tenant, "employee@test.local");
        TestUser hr = FIX.user(tenant, "hr@test.local");
        TestUser outsider = FIX.user(tenant, "outsider@test.local");
        TestFixtures.OrgUnit root = FIX.orgUnit(tenant, "R", null, le, null, TestFixtures.EPOCH, null);
        TestFixtures.OrgUnit sales = FIX.orgUnit(tenant, "SALES", root, le, null, TestFixtures.EPOCH, null);
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?", manager.userId(),
                sales.id());
        UUID hrRole = FIX.role(tenant, TestProcessTypes.HR_ROLE, false, "core.org_unit.view", "core.workflow.view");
        FIX.assign(hr, hrRole, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);
        UUID subject = UUID.randomUUID();
        StartResult started = as(employee, () -> workflow.start(new StartRequest(TestProcessTypes.LEAVE,
                "att.leave_request", subject, 1, "key-" + subject, null, null, le, sales.id(), null, null,
                Map.of("days", 2), Map.of("leaveType", "ANNUAL"), Map.of())));
        return new World(tenant, le, owner, manager, employee, hr, outsider, started.instanceId());
    }

    private static <T> T as(TestUser user, Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(user.tenantId(), user.userId(), user.identityId().toString(),
                "t", "vi-VN"), call);
    }

    private <T> T inTx(TestUser user, Callable<T> call) throws Exception {
        return as(user, () -> new TransactionTemplate(txManager).execute(s -> {
            try {
                return call.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }));
    }

    private ResultActions attach(TestUser user, UUID instanceId, String name, String media, byte[] content)
            throws Exception {
        return mvc.perform(multipart("/api/v1/core/workflow/instances/" + instanceId + "/attachments")
                .file(new MockMultipartFile("file", name, media, content)).with(as(user)));
    }

    private UUID pendingTask(TestUser user) throws Exception {
        String json = mvc.perform(get("/api/v1/core/workflow/tasks").with(as(user)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.<List<String>>read(json, "$[*].taskId").getFirst());
    }

    private static String pdfText(byte[] pdf) throws Exception {
        try (PDDocument d = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(d).replaceAll("\\s+", " ");
        }
    }

    @Test
    void approversAttachFilesThatFollowTheRequestsVisibilityAndTheTrailPrints() throws Exception {
        World w = world("wf-attach");
        UUID inst = w.instanceId();

        // only the requester and the approvers add files; a viewer gets 403, a stranger does not see the request
        attach(w.outsider(), inst, "a.pdf", "application/pdf", PDF).andExpect(status().isNotFound());
        attach(w.hr(), inst, "a.pdf", "application/pdf", PDF).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not-a-participant"));
        // the document service's limits apply
        attach(w.manager(), inst, "run.exe", "application/x-msdownload", new byte[] {'M', 'Z', 0})
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("media-type-not-allowed"));
        attach(w.manager(), inst, "fake.pdf", "application/pdf", "not a pdf".getBytes())
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("file-type-mismatch"));
        String body = attach(w.manager(), inst, "bien-ban.pdf", "application/pdf", PDF)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.documentTypeCode").value("WORKFLOW_ATTACHMENT"))
                .andExpect(jsonPath("$.status").value("PENDING_SCAN"))
                .andReturn().getResponse().getContentAsString();
        UUID doc = UUID.fromString(JsonPath.read(body, "$.id"));

        // a file of another record cannot be cited
        String evidence = DocumentIT.upload(mvc, w.owner(), "EVIDENCE", w.le(), w.le(), "qd.pdf", "application/pdf", PDF)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID foreign = UUID.fromString(JsonPath.read(evidence, "$.id"));
        UUID task = pendingTask(w.manager());
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(w.manager()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"APPROVE\",\"attachmentIds\":[\"" + foreign + "\"]}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("unknown-document"));

        // approve citing the file while its scan is pending
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(w.manager()))
                        .contentType(MediaType.APPLICATION_JSON).header("User-Agent", "JUnit")
                        .content("{\"action\":\"APPROVE\",\"comment\":\"Đồng ý {{le.seal}}\",\"attachmentIds\":[\"" + doc + "\"]}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/core/workflow/instances/" + inst + "/trail").with(as(w.employee())))
                .andExpect(jsonPath("$[?(@.action == 'APPROVE')].attachmentIds[0]").value(doc.toString()));

        // everyone who sees the request lists and downloads it, once clean (download audited: CONFIDENTIAL)
        mvc.perform(get("/api/v1/core/workflow/instances/" + inst + "/attachments").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/v1/core/workflow/instances/" + inst + "/attachments").with(as(w.outsider())))
                .andExpect(status().isNotFound());
        String link = "/api/v1/core/workflow/instances/" + inst + "/attachments/" + doc + "/download-link";
        mvc.perform(post(link).with(as(w.employee()))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("document-not-ready"));
        DocumentIT.scanned(scans, w.tenant(), doc, 1, "CLEAN");
        mvc.perform(post(link).with(as(w.employee()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.fileName").value("bien-ban.pdf"));
        mvc.perform(post(link).with(as(w.outsider()))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/core/workflow/instances/" + inst + "/attachments/" + foreign + "/download-link")
                .with(as(w.employee()))).andExpect(status().isNotFound());
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'DOWNLOAD' and object_id = ?""",
                Integer.class, w.tenant(), doc)).isEqualTo(1);

        // HR approves: the request is decided
        mvc.perform(post("/api/v1/core/workflow/tasks/" + pendingTask(w.hr()) + "/actions").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"Duyệt\"}"))
                .andExpect(status().isNoContent());

        // the printable trail (PDF/A), same visibility as the request, audited PRINT
        byte[] pdf = mvc.perform(get("/api/v1/core/workflow/instances/" + inst + "/trail/pdf").with(as(w.employee())))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment;")))
                .andReturn().getResponse().getContentAsByteArray();
        String text = pdfText(pdf);
        assertThat(text).contains("VẾT PHÊ DUYỆT").contains("Nghỉ phép (test)").contains("employee@test.local")
                .contains("manager@test.local").contains("hr@test.local").contains("Phê duyệt")
                .contains("Đồng ý {{le.seal}}").contains("bien-ban.pdf").contains("JUnit");
        mvc.perform(get("/api/v1/core/workflow/instances/" + inst + "/trail/pdf").with(as(w.outsider())))
                .andExpect(status().isNotFound());
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'PRINT' and object_id = ?""",
                Integer.class, w.tenant(), inst)).isEqualTo(1);

        // the trail as merge fields of a generated document
        UUID template = createTemplate(w.owner());
        String html = "<html><body><p>Duyệt bởi {{wf.final_approver}} lúc {{wf.completed_at}} ({{wf.status}})</p>"
                + "<div>{{wf.trail}}</div><p>{{employee.full_name}}</p></body></html>";
        publish(w.owner(), template, upload(w.owner(), template, "qd.html", html.getBytes(StandardCharsets.UTF_8),
                "2026-01-01", null, 0));
        UUID contract = TestHrDocuments.contract(w.le());
        assertThatThrownBy(() -> inTx(w.owner(), () -> generation.generate(new GenerateRequest(
                TestHrDocuments.CONTRACT_TEMPLATE, w.le(), contract, null, null, LocalDate.of(2026, 3, 1),
                Map.of("employee.full_name", "A"))))).isInstanceOf(ApiException.class)
                .hasMessageContaining("workflow instance");
        Generated g = inTx(w.owner(), () -> generation.generate(new GenerateRequest(TestHrDocuments.CONTRACT_TEMPLATE,
                w.le(), contract, null, null, LocalDate.of(2026, 3, 1), Map.of("employee.full_name", "Lê Văn C"), inst)));
        String key = ADMIN.queryForObject("select object_key from core.document_version where document_id = ?",
                String.class, g.documentId());
        assertThat(pdfText(new TestObjectStorage().get(w.tenant(), key))).contains("Duyệt bởi hr@test.local")
                .contains("Đã phê duyệt").contains("Gửi đề nghị").contains("Đồng ý {{le.seal}}").contains("Lê Văn C");

        // a DOCX template meant for PDF falls back to DOCX without a converter (no raw 503); the trail is one line per action
        UUID v2 = upload(w.owner(), template, "qd.docx", docx("{{wf.trail}}", "{{employee.full_name}}"), "2026-06-01",
                "PDF", 1);
        mvc.perform(post("/api/v1/core/document-templates/" + template + "/versions/" + v2 + "/preview").with(as(w.owner())))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.startsWith(
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document")))
                .andExpect(header().string("X-Yhrm-Pdf-Fallback", "true"));
        mvc.perform(get("/api/v1/core/document-templates/capabilities").with(as(w.owner())))
                .andExpect(jsonPath("$.docxToPdf").value(false));
        publish(w.owner(), template, v2);
        Generated docx = inTx(w.owner(), () -> generation.generate(new GenerateRequest(
                TestHrDocuments.CONTRACT_TEMPLATE, w.le(), contract, null, null, LocalDate.of(2026, 7, 1),
                Map.of("employee.full_name", "Lê Văn C"), inst)));
        assertThat(docx.mediaType()).isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        String docxKey = ADMIN.queryForObject("select object_key from core.document_version where document_id = ?",
                String.class, docx.documentId());
        try (XWPFDocument d = new XWPFDocument(new ByteArrayInputStream(new TestObjectStorage().get(w.tenant(), docxKey)));
                XWPFWordExtractor x = new XWPFWordExtractor(d)) {
            assertThat(x.getText()).contains("manager@test.local – Phê duyệt: Đồng ý").contains("Lê Văn C");
        }
        assertThat(ADMIN.queryForObject("""
                select change ->> 'pdfFallback' from audit.audit_event
                 where tenant_id = ? and action = 'GENERATE' and object_id = ?""", String.class, w.tenant(),
                docx.documentId())).isEqualTo("DOCX");
    }

    @Test
    void theLetterheadAndSealOfALegalEntityAreReadBack() throws Exception {
        World w = world("wf-letterhead");
        mvc.perform(get("/api/v1/core/legal-entities/" + w.le() + "/letterhead").with(as(w.owner())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.letterheadDocumentId").doesNotExist());
        mvc.perform(get("/api/v1/core/legal-entities/" + w.le() + "/letterhead").with(as(w.employee())))
                .andExpect(status().isForbidden());
    }

    private UUID createTemplate(TestUser owner) throws Exception {
        String body = mvc.perform(post("/api/v1/core/document-templates").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + TestHrDocuments.CONTRACT_TEMPLATE + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    private UUID upload(TestUser owner, UUID template, String name, byte[] content, String validFrom, String output,
            int index) throws Exception {
        var req = multipart("/api/v1/core/document-templates/" + template + "/versions")
                .file(new MockMultipartFile("file", name, "application/octet-stream", content)).param("validFrom", validFrom);
        if (output != null) {
            req.param("outputFormat", output);
        }
        String body = mvc.perform(req.with(as(owner))).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.versions[" + index + "].id"));
    }

    private void publish(TestUser owner, UUID template, UUID version) throws Exception {
        mvc.perform(post("/api/v1/core/document-templates/" + template + "/versions/" + version + "/publish")
                .with(as(owner))).andExpect(status().isOk());
    }

    private static byte[] docx(String... paragraphs) throws Exception {
        try (XWPFDocument d = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String p : paragraphs) {
                d.createParagraph().createRun().setText(p);
            }
            d.write(out);
            return out.toByteArray();
        }
    }
}
