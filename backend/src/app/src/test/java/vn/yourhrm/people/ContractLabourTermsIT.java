package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.infra.PiiCipher;
import vn.yourhrm.people.internal.infra.PiiCipher.Sealed;
import vn.yourhrm.people.internal.infra.PiiCipher.Subject;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestObjectStorage;

/**
 * BR-PPL-057 (review 2026-12-07 §3.2, Q2/Q3): the Labour Code art. 21 terms on the contract (jsonb {@code terms},
 * frozen at signing), the authorised signer with the authorisation letter number, pay terms behind the compensation
 * permissions, and the CCCD merged into the contract document only for holders of the sensitive view, audited.
 */
class ContractLabourTermsIT extends ContractTestBase {

    @Autowired
    PiiCipher cipher;

    static final String TERMS = """
            {"contractTypeCode":"DEFINITE","startDate":"2025-01-01","endDate":"2025-12-31",
             "signatoryName":"Lê Văn Giám","signatoryTitle":"Phó giám đốc","signatoryAuthorisationNo":"05/2024/GUQ",
             "signatoryAuthorisationDate":"2024-12-20",
             "labourTerms":{"workplace":"Văn phòng Hà Nội","workingTime":"08:00-17:00, Thứ Hai - Thứ Sáu",
               "payBasis":"GROSS","salaryAmount":15000000,"paymentMethod":"Chuyển khoản",
               "paymentTiming":"Ngày 05 hằng tháng","allowances":[{"name":"Phụ cấp ăn trưa","amount":730000}],
               "socialInsurance":"Tham gia BHXH, BHYT, BHTN theo quy định"}}""";

    /** A user with the contract permissions but without the compensation (and sensitive) ones. */
    static TestUser clerk(World w) {
        List<String> codes = new ArrayList<>(FIX.allCorePermissions());
        codes.addAll(List.of(PeoplePermissions.CONTRACT_VIEW, PeoplePermissions.CONTRACT_CREATE,
                PeoplePermissions.CONTRACT_UPDATE));
        return PPL.userWith(w.tenant(), "TENANT", List.of(), codes.toArray(String[]::new));
    }

    @Test
    void termsAndAuthorisedSignerAreStoredAndPayIsMaskedWithoutTheCompensationView() throws Exception {
        World w = world("ctr-terms");
        String body = createContract(w.hr(), w.emp().employmentId(), TERMS)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.signatoryAuthorisationNo").value("05/2024/GUQ"))
                .andExpect(jsonPath("$.signatoryAuthorisationDate").value("2024-12-20"))
                .andExpect(jsonPath("$.terms.workplace").value("Văn phòng Hà Nội"))
                .andExpect(jsonPath("$.terms.salaryAmount").value(15000000))
                .andExpect(jsonPath("$.terms.currencyCode").value("VND"))
                .andExpect(jsonPath("$.terms.allowances[0].amount").value(730000))
                .andExpect(jsonPath("$.payTermsMasked").value(false))
                .andExpect(jsonPath("$.missingTerms[0]").value("employeeAddress"))
                .andReturn().getResponse().getContentAsString();
        UUID c = id(body);
        assertThat(ADMIN.queryForObject("select terms->>'salaryAmount' from hr.contract where id = ?", String.class, c))
                .isEqualTo("15000000");

        TestUser clerk = clerk(w);
        mvc.perform(get("/api/v1/people/contracts/" + c).with(as(clerk))).andExpect(status().isOk())
                .andExpect(jsonPath("$.payTermsMasked").value(true))
                .andExpect(jsonPath("$.terms.salaryAmount").doesNotExist())
                .andExpect(jsonPath("$.terms.payBasis").doesNotExist())
                .andExpect(jsonPath("$.terms.allowances[0].name").value("Phụ cấp ăn trưa"))
                .andExpect(jsonPath("$.terms.allowances[0].amount").doesNotExist())
                .andExpect(jsonPath("$.terms.workplace").value("Văn phòng Hà Nội"));

        // the clerk edits the non-pay terms: the pay terms they cannot see are kept
        mvc.perform(put("/api/v1/people/contracts/" + c).with(as(clerk)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"terms\":{\"contractTypeCode\":\"DEFINITE\",\"startDate\":\"2025-01-01\","
                                + "\"endDate\":\"2025-12-31\",\"signatoryName\":\"Lê Văn Giám\","
                                + "\"signatoryAuthorisationNo\":\"06/2024/GUQ\",\"labourTerms\":{\"workplace\":\"Chi nhánh HCM\","
                                + "\"allowances\":[{\"name\":\"Phụ cấp ăn trưa\"}]}}}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.terms.workplace").value("Chi nhánh HCM"));
        assertThat(ADMIN.queryForObject("""
                select terms->>'salaryAmount' || '|' || (terms->'allowances'->0->>'amount') || '|' || signatory_authorisation_no
                  from hr.contract where id = ?""", String.class, c)).isEqualTo("15000000|730000|06/2024/GUQ");

        // ... but cannot set pay terms
        createContract(clerk, PPL.employee(w.tenant(), w.le(), w.unit(), "Trần", "Bình", HIRE).employmentId(), TERMS)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("compensation-not-permitted"));

        // a letter date needs its number
        createContract(w.hr(), w.emp().employmentId(), "{\"contractTypeCode\":\"INDEFINITE\",\"startDate\":\"2026-01-01\","
                + "\"signatoryName\":\"A\",\"signatoryAuthorisationDate\":\"2024-12-20\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("authorisation-no-required"));
    }

    @Test
    void signingFreezesTheTermsCompletedFromMasterData() throws Exception {
        World w = world("ctr-terms-sign");
        ADMIN.update("""
                insert into hr.person_address (tenant_id, person_id, address_type, province_code, address_line, valid_from)
                values (?, ?, 'PERMANENT', '01', '12 Phố Huế', ?)""", w.tenant(), w.emp().personId(), Date.valueOf(HIRE));
        ADMIN.update("""
                insert into hr.salary_record (tenant_id, id, employment_id, pay_basis, base_salary_amount, action_code, valid_from)
                values (?, ?, ?, 'GROSS', 20000000, 'HIRE', ?)""", w.tenant(), Ids.newId(), w.emp().employmentId(),
                Date.valueOf(HIRE));
        UUID c = id(createContract(w.hr(), w.emp().employmentId(), "{\"contractTypeCode\":\"INDEFINITE\","
                + "\"startDate\":\"2025-01-01\",\"labourTerms\":{\"workingTime\":\"40 giờ/tuần\"}}")
                .andReturn().getResponse().getContentAsString());
        assertThat(ADMIN.queryForObject("select terms_snapshot_at is null from hr.contract where id = ?", Boolean.class, c))
                .isTrue();

        sign(w.hr(), "/api/v1/people/contracts/" + c + "/sign", "2025-01-01", 0)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.terms.workingTime").value("40 giờ/tuần"))
                .andExpect(jsonPath("$.terms.salaryAmount").value(20000000))
                .andExpect(jsonPath("$.terms.payBasis").value("GROSS"))
                .andExpect(jsonPath("$.termsSnapshotAt").exists());
        String address = ADMIN.queryForObject("select terms->>'employeeAddress' from hr.contract where id = ?",
                String.class, c);
        assertThat(address).startsWith("12 Phố Huế");
        assertThat(ADMIN.queryForObject("select jsonb_exists_all(terms->'defaulted', array['salaryAmount','employeeAddress']) "
                + "from hr.contract where id = ?", Boolean.class, c)).isTrue();
        // terms still missing (workplace, SI clause) are audited, not blocked [verify-legal]
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'SIGN_WITH_MISSING_TERMS'
                   and object_id = ?""", Integer.class, w.tenant(), c)).isEqualTo(1);
        // a signed contract's terms are edited only by appendix
        mvc.perform(put("/api/v1/people/contracts/" + c).with(as(w.hr())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1,\"terms\":{\"labourTerms\":{\"workplace\":\"X\"}}}"))
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void theDatabaseNeverStoresTheNationalIdInTheTerms() {
        World w = world("ctr-terms-ck");
        UUID c = Ids.newId();
        assertThatThrownBy(() -> ADMIN.update("""
                insert into hr.contract (tenant_id, id, employment_id, contract_no, contract_type_code, start_date, terms)
                values (?, ?, ?, 'X-1', 'INDEFINITE', '2025-01-01', '{"nationalId":"001090000123"}')""",
                w.tenant(), c, w.emp().employmentId())).hasMessageContaining("contract_terms_shape_ck");
        assertThatThrownBy(() -> ADMIN.update("""
                insert into hr.contract (tenant_id, id, employment_id, contract_no, contract_type_code, start_date, terms)
                values (?, ?, ?, 'X-2', 'INDEFINITE', '2025-01-01', '{"salaryAmount":-1}')""",
                w.tenant(), c, w.emp().employmentId())).hasMessageContaining("contract_terms_shape_ck");
    }

    @Test
    void theContractDocumentMergesTheTermsAndTheCccdOnlyWithTheSensitiveViewAudited() throws Exception {
        World w = world("ctr-terms-doc");
        Sealed sealed = as(w.hr(), () -> cipher.encrypt(Subject.person(w.tenant(), w.emp().personId()), "national_id",
                "001090000123"));
        ADMIN.update("""
                update hr.person set national_id_type = 'CCCD', national_id_enc = ?, national_id_last4 = ?,
                       subject_key_version = ? where id = ?""", sealed.ciphertext(), PiiCipher.last4("001090000123"),
                sealed.keyVersion(), w.emp().personId());
        UUID c = id(createContract(w.hr(), w.emp().employmentId(), TERMS).andReturn().getResponse().getContentAsString());

        TestUser owner = FIX.owner(w.tenant());
        UUID template = id(mvc.perform(post("/api/v1/core/document-templates").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"HR_LABOUR_CONTRACT\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        String html = """
                <html><body><p>Đại diện {{signatory.name}} theo giấy ủy quyền số {{signatory.authorisation_no}}
                ngày {{signatory.authorisation_date}}</p>
                <p>{{employee.full_name}}, {{employee.national_id_type}} số {{employee.national_id}}</p>
                <p>Địa điểm: {{contract.workplace}}. Giờ làm: {{contract.working_time}}</p>
                <p>Lương: {{contract.salary_amount}} {{contract.currency}} ({{contract.pay_basis_vi}}). Phụ cấp:
                {{contract.allowances}}. BHXH: {{contract.social_insurance}}</p></body></html>""";
        String uploaded = mvc.perform(multipart("/api/v1/core/document-templates/" + template + "/versions")
                        .file(new MockMultipartFile("file", "hd.html", "text/html", html.getBytes(StandardCharsets.UTF_8)))
                        .param("validFrom", "2025-01-01").with(as(owner)))
                .andReturn().getResponse().getContentAsString();
        UUID version = UUID.fromString(JsonPath.read(uploaded, "$.versions[0].id"));
        mvc.perform(post("/api/v1/core/document-templates/" + template + "/versions/" + version + "/publish")
                .with(as(owner))).andExpect(status().isOk());

        // HR admin: holds hr.person.view_sensitive and hr.compensation.view
        String clear = pdfText(w, mvc.perform(post("/api/v1/people/contracts/" + c + "/document").with(as(w.hr())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(clear).contains("05/2024/GUQ").contains("20/12/2024").contains("001090000123")
                .contains("Văn phòng Hà Nội").contains("15.000.000").contains("Phụ cấp ăn trưa: 730.000")
                .contains("Tham gia BHXH");
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'READ_SENSITIVE'
                   and object_id = ?""", Integer.class, w.tenant(), w.emp().personId())).isPositive();
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'MERGE_NATIONAL_ID'
                   and object_id = ?""", Integer.class, w.tenant(), c)).isEqualTo(1);

        // compensation view but no sensitive view: CCCD masked, nothing audited as a sensitive merge
        List<String> codes = new ArrayList<>(FIX.allCorePermissions());
        codes.addAll(List.of(PeoplePermissions.CONTRACT_VIEW, PeoplePermissions.CONTRACT_UPDATE,
                PeoplePermissions.COMPENSATION_VIEW));
        TestUser payroll = PPL.userWith(w.tenant(), "TENANT", List.of(), codes.toArray(String[]::new));
        String masked = pdfText(w, mvc.perform(post("/api/v1/people/contracts/" + c + "/document").with(as(payroll)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(masked).contains("••••0123").doesNotContain("001090000123").contains("15.000.000");
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'MERGE_NATIONAL_ID'
                   and object_id = ?""", Integer.class, w.tenant(), c)).isEqualTo(1);

        // no compensation view: the contract prints pay terms, so it cannot be generated
        mvc.perform(post("/api/v1/people/contracts/" + c + "/document").with(as(clerk(w))))
                .andExpect(status().isNotFound());
    }

    private static String pdfText(World w, String generated) throws Exception {
        UUID doc = UUID.fromString(JsonPath.read(generated, "$.documentId"));
        String key = ADMIN.queryForObject("""
                select dv.object_key from core.document d
                  join core.document_version dv on dv.tenant_id = d.tenant_id and dv.document_id = d.id
                 where d.tenant_id = ? and d.id = ? limit 1""", String.class, w.tenant(), doc);
        try (PDDocument d = Loader.loadPDF(new TestObjectStorage().get(w.tenant(), key))) {
            return new PDFTextStripper().getText(d).replaceAll("\\R", " ");
        }
    }
}
