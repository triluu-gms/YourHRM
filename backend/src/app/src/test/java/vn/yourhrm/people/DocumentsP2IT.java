package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.documents.EmployeeDocumentService;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestESignatureProvider;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;
import vn.yourhrm.support.TestObjectStorage;

/**
 * People phase-2 documents (Dev2 ppl-p2): e-signature of a labour contract (BR-PPL-058), the employee document
 * repository with retention, legal hold and the verifiable purge (BR-PPL-133, NFR-PPL-012), the retention purge of a
 * former employee (BR-PPL-154), HR letters on request (BR-PPL-132) and the foreign-worker report (BR-PPL-143).
 */
class DocumentsP2IT extends ContractTestBase {

    static final String API = "/api/v1/people";
    static final String RETENTION = "privacy.retention.labour_records_years";

    @Autowired
    EmployeeDocumentService repository;

    void template(TestUser owner, String code, String html) throws Exception {
        String body = mvc.perform(post("/api/v1/core/document-templates").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID template = id(body);
        String uploaded = mvc.perform(multipart("/api/v1/core/document-templates/" + template + "/versions")
                        .file(new MockMultipartFile("file", "t.html", "text/html", html.getBytes(StandardCharsets.UTF_8)))
                        .param("validFrom", "2020-01-01").with(as(owner)))
                .andReturn().getResponse().getContentAsString();
        UUID version = UUID.fromString(JsonPath.read(uploaded, "$.versions[0].id"));
        mvc.perform(post("/api/v1/core/document-templates/" + template + "/versions/" + version + "/publish")
                .with(as(owner))).andExpect(status().isOk());
    }

    static String pdfText(UUID tenant, UUID documentId) throws Exception {
        String key = ADMIN.queryForObject("""
                select object_key from core.document_version where tenant_id = ? and document_id = ?
                 order by version_no desc limit 1""", String.class, tenant, documentId);
        try (PDDocument d = Loader.loadPDF(new TestObjectStorage().get(tenant, key))) {
            return new PDFTextStripper().getText(d).replaceAll("\\R", " ");
        }
    }

    // ============================================================================================ e-signature

    @Test
    void aContractIsSignedElectronicallyByTheEmployeeThenTheEmployerAndRegisteredNationally() throws Exception {
        World w = world("ppl2-esign");
        TestUser owner = FIX.owner(w.tenant());
        template(owner, "HR_LABOUR_CONTRACT", "<html><body><p>HĐLĐ {{contract.no}} - {{employee.full_name}}</p></body></html>");
        ADMIN.update("insert into hr.person_contact (tenant_id, person_id, contact_type, contact_value, is_primary) "
                + "values (?, ?, 'PERSONAL_EMAIL', 'an.nguyen@mail.test', true)", w.tenant(), w.emp().personId());
        UUID c = id(createContract(w.hr(), w.emp().employmentId(), "{\"contractTypeCode\":\"DEFINITE\","
                + "\"startDate\":\"2025-01-01\",\"endDate\":\"2025-12-31\",\"signatoryName\":\"Lê Văn Giám\","
                + "\"signatoryTitle\":\"Giám đốc\"}").andReturn().getResponse().getContentAsString());

        postJson(w.hr(), API + "/contracts/" + c + "/esign", "{}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("signer-email-missing"));
        String sent = postJson(w.hr(), API + "/contracts/" + c + "/esign",
                "{\"employerSignerEmail\":\"giam.le@corp.test\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.signers[0].role").value("EMPLOYEE"))
                .andExpect(jsonPath("$.signers[1].name").value("Lê Văn Giám"))
                .andReturn().getResponse().getContentAsString();
        UUID env = id(sent);
        assertThat(ADMIN.queryForObject("select esign_status from hr.contract where id = ?", String.class, c))
                .isEqualTo("SENT");
        // one open envelope per contract
        postJson(w.hr(), API + "/contracts/" + c + "/esign", "{\"employerSignerEmail\":\"giam.le@corp.test\"}")
                .andExpect(status().isConflict());
        assertThat(TestESignatureProvider.sent("env-" + env).signers()).extracting(s -> s.email())
                .containsExactly("an.nguyen@mail.test", "giam.le@corp.test");

        TestESignatureProvider.signBy("env-" + env, "an.nguyen@mail.test");
        postJson(w.hr(), API + "/esign/envelopes/" + env + "/refresh", "{}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EMPLOYEE_SIGNED"));
        assertThat(ADMIN.queryForObject("select esign_status from hr.contract where id = ?", String.class, c))
                .isEqualTo("PARTIALLY_SIGNED");

        TestESignatureProvider.signBy("env-" + env, "giam.le@corp.test");
        postJson(w.hr(), API + "/esign/envelopes/" + env + "/refresh", "{}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.signedDocumentId").exists())
                .andExpect(jsonPath("$.certificates.length()").value(2))
                .andExpect(jsonPath("$.nationalPlatformStatus").value("NONE"));
        Map<String, Object> contract = ADMIN.queryForMap("select status, esign_status, document_id from hr.contract where id = ?", c);
        assertThat(contract).containsEntry("status", "ACTIVE").containsEntry("esign_status", "SIGNED");
        assertThat(events(w.tenant(), "people.ContractChanged")).isNotEmpty();
        assertThat(ADMIN.queryForObject("""
                select count(*) from hr.hr_document where tenant_id = ? and person_id = ? and category_code = 'ESIGNED_DOCUMENT'
                   and source_entity = 'hr.contract' and source_id = ?""", Integer.class, w.tenant(), w.emp().personId(), c))
                .isEqualTo(1);

        // national e-labour-contract platform (fake connector)
        postJson(w.hr(), API + "/esign/envelopes/" + env + "/national-registration", "{}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.nationalPlatformStatus").value("REGISTERED"));
        assertThat(ADMIN.queryForObject("select national_platform_ref from hr.contract where id = ?", String.class, c))
                .startsWith("VN-ELC-");

        // a declined envelope frees the subject for a new one
        Employee b = PPL.employee(w.tenant(), w.le(), w.unit(), "Phạm", "Bình", HIRE);
        UUID c2 = id(createContract(w.hr(), b.employmentId(), definite("2025-01-01", "2025-12-31"))
                .andReturn().getResponse().getContentAsString());
        UUID env2 = id(postJson(w.hr(), API + "/contracts/" + c2 + "/esign", "{\"employerSignerName\":\"Giám đốc\","
                + "\"employerSignerEmail\":\"giam.le@corp.test\",\"employeeEmail\":\"binh@mail.test\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        TestESignatureProvider.declineBy("env-" + env2, "binh@mail.test", "Không đồng ý điều khoản");
        postJson(w.hr(), API + "/esign/envelopes/" + env2 + "/refresh", "{}")
                .andExpect(jsonPath("$.status").value("DECLINED"));
        assertThat(ADMIN.queryForObject("select esign_status from hr.contract where id = ?", String.class, c2))
                .isEqualTo("DECLINED");
        postJson(w.hr(), API + "/contracts/" + c2 + "/esign", "{\"employerSignerName\":\"Giám đốc\","
                + "\"employerSignerEmail\":\"giam.le@corp.test\",\"employeeEmail\":\"binh@mail.test\"}")
                .andExpect(status().isCreated());
    }

    // ============================================================================================ repository

    @Test
    void documentsAreKeptByCategoryHeldAndPurgedVerifiablyThenTheFormerEmployeeIsAnonymised() throws Exception {
        World w = world("ppl2-docs");
        TestLegalParameters.define(w.tenant(), RETENTION, 5);
        Employee old = PPL.employee(w.tenant(), w.le(), w.unit(), "Trần", "Cũ", LocalDate.of(2010, 1, 4));
        mvc.perform(get(API + "/document-categories").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.code == 'LABOUR_CONTRACT')].effectiveRetentionYears").value(5))
                .andExpect(jsonPath("$[?(@.code == 'OTHER')].effectiveRetentionYears").value(5));
        // a statutory category cannot go below the legal floor
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(API + "/document-categories/TRAINING_RECORD")
                        .with(as(w.hr())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nameVi\":\"Hồ sơ đào tạo\",\"retentionYears\":2,\"statutory\":true,\"essVisible\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.effectiveRetentionYears").value(5));

        String filed = mvc.perform(multipart(API + "/persons/" + old.personId() + "/documents")
                        .file(new MockMultipartFile("file", "bang.pdf", "application/pdf", PDF))
                        .param("categoryCode", "OTHER").param("title", "Giấy tờ khác").with(as(w.hr())))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.retentionUntil").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        UUID doc = id(filed);
        mvc.perform(multipart(API + "/persons/" + old.personId() + "/documents")
                        .file(new MockMultipartFile("file", "kham.pdf", "application/pdf", PDF))
                        .param("categoryCode", "HEALTH").with(as(w.hr())))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.confidentiality").value("RESTRICTED"));
        // a viewer without manage rights does not see RESTRICTED documents
        TestUser viewer = PPL.userWith(w.tenant(), "TENANT", List.of(), PeoplePermissions.EMPLOYEE_DOCUMENT_VIEW);
        mvc.perform(get(API + "/persons/" + old.personId() + "/documents").with(as(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));

        // the employment ended long ago: the retention runs from the end
        ADMIN.update("update hr.employment set status = 'TERMINATED', end_date = '2019-12-31' where id = ?",
                old.employmentId());
        as(w.hr(), () -> repository.computeRetention(LocalDate.now()));
        assertThat(ADMIN.queryForObject("select retention_until from hr.hr_document where id = ?", LocalDate.class, doc))
                .isEqualTo(LocalDate.of(2024, 12, 31));
        // Core's copy of the stored files runs from the same anchor (core.api.DocumentRetention, BR-CORE-104)
        assertThat(ADMIN.queryForList("""
                select cd.retention_class || ':' || cd.retention_anchor_date from core.document cd
                  join hr.hr_document d on d.tenant_id = cd.tenant_id and d.document_id = cd.id
                 where d.person_id = ? order by 1""", String.class, old.personId()))
                .isNotEmpty().allMatch(v -> v.equals("EMPLOYEE_FILE:2019-12-31"));

        // a legal hold keeps everything of the person
        UUID hold = id(postJson(w.hr(), API + "/persons/" + old.personId() + "/legal-holds",
                "{\"reason\":\"Tranh chấp lao động\",\"caseRef\":\"TA-2026-01\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        mvc.perform(get(API + "/retention/documents/due").with(as(w.hr())))
                .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].held").value(true));
        postJson(w.hr(), API + "/retention/documents/purge", "{}")
                .andExpect(jsonPath("$.purged").value(0)).andExpect(jsonPath("$.heldBack").value(2));
        mvc.perform(get(API + "/retention/persons/due").with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.personId == '" + old.personId() + "')].stage").value("FULL"))
                .andExpect(jsonPath("$[?(@.personId == '" + old.personId() + "')].held").value(true));
        postJson(w.hr(), API + "/retention/persons/purge", "{}").andExpect(jsonPath("$.heldBack").value(1));

        postJson(w.hr(), API + "/legal-holds/" + hold + "/release", "{\"reason\":\"Vụ việc đã kết thúc\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED"));
        postJson(w.hr(), API + "/retention/documents/purge", "{}").andExpect(jsonPath("$.purged").value(2));
        assertThat(ADMIN.queryForObject("select status from hr.hr_document where id = ?", String.class, doc))
                .isEqualTo("PURGED");
        mvc.perform(get(API + "/employee-documents/" + doc + "/link").with(as(w.hr())))
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("document-purged"));

        postJson(w.hr(), API + "/retention/persons/purge", "{}").andExpect(jsonPath("$.full").value(1));
        assertThat(ADMIN.queryForObject("select is_anonymised from hr.person where id = ?", Boolean.class,
                old.personId())).isTrue();
        assertThat(events(w.tenant(), "people.PersonRetentionPurged")).hasSize(1);
        // the purge chain verifies, and a tampered row is found
        mvc.perform(get(API + "/retention/purge-log/verify").with(as(w.hr())))
                .andExpect(jsonPath("$.entries").value(3)).andExpect(jsonPath("$.valid").value(true));
        ADMIN.update("update hr.employee_document_purge_log set category_code = 'LABOUR_CONTRACT' "
                + "where tenant_id = ? and seq = 2", w.tenant());
        mvc.perform(get(API + "/retention/purge-log/verify").with(as(w.hr())))
                .andExpect(jsonPath("$.valid").value(false)).andExpect(jsonPath("$.firstBrokenSeq").value(2));
        // the live employee is never a candidate
        mvc.perform(get(API + "/retention/persons/due").with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.personId == '" + w.emp().personId() + "')]").isEmpty());
    }

    // ============================================================================================ letters

    @Test
    void anEmployeeRequestsALetterWhichIsGeneratedAfterApprovalAndHrIssuesIncomeConfirmations() throws Exception {
        World w = world("ppl2-letter");
        TestUser owner = FIX.owner(w.tenant());
        template(owner, "HR_LETTER_EMPLOYMENT_CONFIRMATION", "<html><body><p>XÁC NHẬN: {{employee.full_name}} "
                + "({{employee.no}}) làm việc từ {{employment.hire_date}} - {{employment.status_vi}}. "
                + "Mục đích: {{letter.purpose}}</p></body></html>");
        List<String> codes = new ArrayList<>(FIX.allCorePermissions());
        codes.addAll(PPL.allHrPermissions());
        UUID role = FIX.role(w.tenant(), "HR_ADMIN", false, codes.toArray(String[]::new));
        TestUser approver = FIX.user(w.tenant(), "approver@test.local");
        FIX.assign(approver, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser me = PPL.userWith(w.tenant(), "SELF", List.of(), PeoplePermissions.ESS_VIEW,
                PeoplePermissions.ESS_REQUEST);
        PPL.link(me, w.emp());

        UUID letter = id(postJson(me, API + "/me/letters", "{\"letterType\":\"EMPLOYMENT_CONFIRMATION\","
                + "\"purpose\":\"Vay vốn ngân hàng\",\"addressee\":\"Ngân hàng A\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.workflowInstanceId").exists())
                .andReturn().getResponse().getContentAsString());
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, letter);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
        String mine = mvc.perform(get(API + "/me/letters").with(as(me)))
                .andExpect(jsonPath("$[0].status").value("ISSUED")).andExpect(jsonPath("$[0].documentId").exists())
                .andReturn().getResponse().getContentAsString();
        UUID docId = UUID.fromString(JsonPath.read(mine, "$[0].documentId"));
        assertThat(pdfText(w.tenant(), docId)).contains("Nguyễn An").contains("Vay vốn ngân hàng")
                .contains("Đang làm việc");
        mvc.perform(get(API + "/me/letters/" + letter + "/link").with(as(me))).andExpect(status().isOk());
        // filed in the repository, visible in ESS
        mvc.perform(get(API + "/me/employee-documents").with(as(me)))
                .andExpect(jsonPath("$[?(@.categoryCode == 'HR_LETTER')]").isNotEmpty());

        // HR issues an income confirmation: no template yet → FAILED, retried once published
        UUID income = id(postJson(w.hr(), API + "/letters", "{\"employmentId\":\"" + w.emp().employmentId()
                + "\",\"letterType\":\"INCOME_CONFIRMATION\",\"incomeMonths\":3}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureReason").exists()).andReturn().getResponse().getContentAsString());
        template(owner, "HR_LETTER_INCOME_CONFIRMATION", "<html><body><p>{{employee.full_name}}: bình quân "
                + "{{income.average_gross}} {{income.currency}} trong {{income.months}} tháng</p></body></html>");
        String retried = postJson(w.hr(), API + "/letters/" + income + "/retry", "{}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ISSUED"))
                .andReturn().getResponse().getContentAsString();
        assertThat(pdfText(w.tenant(), UUID.fromString(JsonPath.read(retried, "$.documentId"))))
                .contains("25.000.000 VND trong 3 tháng");
        mvc.perform(get(API + "/letters").param("personId", w.emp().personId().toString()).with(as(w.hr())))
                .andExpect(jsonPath("$.length()").value(2));
    }

    // ============================================================================================ foreign workers

    @Test
    void theForeignWorkerReportListsForeignNationalsWithTheirPermits() throws Exception {
        World w = world("ppl2-fw");
        TestLegalParameters.define(w.tenant(), "report.foreign_worker.periods", Map.of(
                "H1", Map.of("start_month", 1, "end_month", 6, "due_month", 7, "due_day", 5),
                "H2", Map.of("start_month", 7, "end_month", 12, "due_month", 1, "due_day", 5, "due_year_offset", 1)));
        TestLegalParameters.define(w.tenant(), "report.foreign_worker.form", Map.of("form_code", "01/PLI-NN",
                "title_vi", "Báo cáo tình hình sử dụng người lao động nước ngoài"));
        Employee jp = PPL.employee(w.tenant(), w.le(), w.unit(), "Tanaka", "Ken", LocalDate.of(2026, 2, 1));
        Employee kr = PPL.employee(w.tenant(), w.le(), w.unit(), "Kim", "Min", LocalDate.of(2025, 3, 1));
        ADMIN.update("update hr.person set nationality_code = 'JP' where id = ?", jp.personId());
        ADMIN.update("update hr.person set nationality_code = 'KR' where id = ?", kr.personId());
        ADMIN.update("""
                insert into hr.work_permit (tenant_id, person_id, employment_id, permit_type, permit_no,
                       job_title_on_permit, valid_from, valid_to, status)
                values (?, ?, ?, 'WORK_PERMIT', 'GP-001', 'Chuyên gia', '2026-01-15', '2028-01-15', 'ACTIVE')""",
                w.tenant(), jp.personId(), jp.employmentId());
        String body = postJson(w.hr(), "/api/v1/people/statutory-reports", "{\"legalEntityId\":\"" + w.le()
                + "\",\"reportType\":\"FOREIGN_WORKER\",\"year\":2026,\"period\":\"H1\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.report.reportType").value("FOREIGN_WORKER"))
                .andExpect(jsonPath("$.report.dueDate").value("2026-07-05"))
                .andExpect(jsonPath("$.report.rowCount").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat((Integer) JsonPath.read(body, "$.content.employedAtEnd")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(body, "$.content.hiredInPeriod")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(body, "$.content.withoutValidPermit")).isEqualTo(1);
        assertThat(JsonPath.<List<String>>read(body, "$.content.rows[?(@.nationalityCode == 'JP')].permitNo"))
                .containsExactly("GP-001");
    }
}
