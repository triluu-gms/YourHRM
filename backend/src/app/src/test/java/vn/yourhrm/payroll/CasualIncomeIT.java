package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.PersonTestData;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Casual income and 08/CK-TNCN commitments (US-PAY-074..076): the payee register with encrypted identifiers, payments
 * withheld at 10% / 20% or not (threshold, commitment), a commitment passing the annual threshold becomes EXCEEDED,
 * an employee's own commitment on ESS (SELF scope), and the tax code check of a legal entity. Legal values are BRD §5
 * examples ({@code [verify-legal]}): annual threshold 12 x 11,000,000 = 132,000,000.
 */
class CasualIncomeIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);

    @Autowired
    ApplicationEventPublisher events;

    @BeforeAll
    static void referenceData() {
        PersonTestData.adminUnits(ADMIN);
    }

    ResultActions postJson(TestUser user, String url, String json) throws Exception {
        return mvc.perform(post(url).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    String payment(TestUser u, UUID payee, UUID le, String date, String gross) throws Exception {
        return postJson(u, "/api/v1/payroll/casual/payments", """
                {"casualPayeeId":"%s","legalEntityId":"%s","paymentDate":"%s","grossAmount":%s,
                 "contractRef":"HĐDV-01","description":"Phí dịch vụ"}""".formatted(payee, le, date, gross))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }

    @Test
    void casualPayeesPaymentsAndCommitments() throws Exception {
        UUID tenant = FIX.tenant("pay-casual");
        String suffix = tenant.toString().substring(24);
        PersonTestData.codes(ADMIN, tenant);
        TestLegalParameters.define(tenant, "person.tax_code.personal_id_as_tax_code_from", "2025-07-01");
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        PitLedgerIT.pitLaw(tenant);
        UUID role = FIX.role(tenant, "PAY_CASUAL", false, PayrollPermissions.PIT_VIEW, PayrollPermissions.PIT_UPDATE);
        TestUser cb = FIX.user(tenant, "cb-" + suffix + "@test.local");
        FIX.assign(cb, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser le2Only = FIX.user(tenant, "cb2-" + suffix + "@test.local");
        FIX.assign(le2Only, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);

        // ---- payees (US-PAY-075): encrypted identifiers, masked views, duplicates, tax code check
        String body = postJson(cb, "/api/v1/payroll/casual/payees", """
                {"fullName":"Lê Văn Cộng Tác","idDocType":"CCCD","nationalId":"001 090-012345",
                 "taxCode":"0100109106","bankCode":"VCB","accountNo":"0071000123456"}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.nationalIdLast4").value("2345"))
                .andExpect(jsonPath("$.taxCodeLast4").value("9106"))
                .andExpect(jsonPath("$.hasTaxCode").value(true))
                .andExpect(jsonPath("$.residency").value("RESIDENT"))
                .andReturn().getResponse().getContentAsString();
        UUID payee = UUID.fromString(JsonPath.read(body, "$.id"));
        byte[] enc = ADMIN.queryForObject("select national_id_enc from pay.casual_payee where id = ?", byte[].class,
                payee);
        assertThat(new String(enc, StandardCharsets.ISO_8859_1)).doesNotContain("012345");
        postJson(cb, "/api/v1/payroll/casual/payees", """
                {"fullName":"Trùng","idDocType":"CCCD","nationalId":"001090012345"}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("casual-payee-exists"));
        postJson(cb, "/api/v1/payroll/casual/payees", """
                {"fullName":"Sai mã","taxCode":"0100109107"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("tax-code-invalid-check-digit"));
        mvc.perform(get("/api/v1/payroll/casual/payees").param("idNumber", "001090012345").with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(payee.toString()));

        // ---- payments: below the threshold, 10%
        mvc.perform(post("/api/v1/payroll/casual/payments").with(as(cb)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"casualPayeeId":"%s","legalEntityId":"%s","paymentDate":"2027-01-10",
                                 "grossAmount":1500000}""".formatted(payee, le)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.withholdingMethod").value("NONE_BELOW_THRESHOLD"))
                .andExpect(jsonPath("$.pitAmount").value(0));
        String p2 = payment(cb, payee, le, "2027-01-20", "5000000");
        assertThat(((Number) JsonPath.read(p2, "$.pitAmount")).intValue()).isEqualTo(500000);
        assertThat((String) JsonPath.read(p2, "$.withholdingMethod")).isEqualTo("FLAT_10");
        assertThat(((Number) JsonPath.read(p2, "$.netAmount")).intValue()).isEqualTo(4500000);
        assertThat((String) JsonPath.read(p2, "$.taxMonth")).isEqualTo("2027-01-01");
        UUID payment2 = UUID.fromString(JsonPath.read(p2, "$.id"));
        // another legal entity's user does not see it
        mvc.perform(post("/api/v1/payroll/casual/payments/" + payment2 + "/approve").with(as(le2Only)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/payroll/casual/payments/" + payment2 + "/approve").with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        mvc.perform(post("/api/v1/payroll/casual/payments/" + payment2 + "/paid").with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
        mvc.perform(post("/api/v1/payroll/casual/payments/" + payment2 + "/cancel").with(as(cb)))
                .andExpect(status().isConflict());

        // ---- commitment (US-PAY-076): above the threshold refused, one per year
        postJson(cb, "/api/v1/payroll/pit/commitments", """
                {"payeeKind":"CASUAL","casualPayeeId":"%s","taxYear":2027,"estimatedIncome":200000000}"""
                .formatted(payee)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("commitment-estimate-above-threshold"));
        String c = postJson(cb, "/api/v1/payroll/pit/commitments", """
                {"payeeKind":"CASUAL","casualPayeeId":"%s","taxYear":2027,"estimatedIncome":100000000}"""
                .formatted(payee)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("VALID"))
                .andExpect(jsonPath("$.submittedVia").value("ADMIN"))
                .andReturn().getResponse().getContentAsString();
        UUID commitment = UUID.fromString(JsonPath.read(c, "$.id"));
        postJson(cb, "/api/v1/payroll/pit/commitments", """
                {"payeeKind":"CASUAL","casualPayeeId":"%s","taxYear":2027,"estimatedIncome":10000000}"""
                .formatted(payee)).andExpect(status().isConflict());

        // with the commitment: no withholding
        String p3 = payment(cb, payee, le, "2027-02-10", "5000000");
        assertThat((String) JsonPath.read(p3, "$.withholdingMethod")).isEqualTo("NONE_COMMITMENT");
        assertThat((String) JsonPath.read(p3, "$.commitmentId")).isEqualTo(commitment.toString());

        // the year passes 132,000,000: withheld, and the commitment is EXCEEDED on approval
        String p4 = payment(cb, payee, le, "2027-03-10", "125000000");
        assertThat((String) JsonPath.read(p4, "$.withholdingMethod")).isEqualTo("FLAT_10");
        assertThat(JsonPath.<List<String>>read(p4, "$.warnings").getFirst()).startsWith("commitment-exceeded");
        mvc.perform(post("/api/v1/payroll/casual/payments/" + JsonPath.read(p4, "$.id") + "/approve").with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pitAmount").value(12500000));
        mvc.perform(get("/api/v1/payroll/pit/commitments").param("casualPayeeId", payee.toString())
                        .with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("EXCEEDED"))
                .andExpect(jsonPath("$[0].exceededAt").isNotEmpty());

        // a non-resident payee: 20% on every payment
        String nr = postJson(cb, "/api/v1/payroll/casual/payees", """
                {"fullName":"John Smith","idDocType":"PASSPORT","nationalId":"C1234567","residency":"NON_RESIDENT"}""")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String p5 = payment(cb, UUID.fromString(JsonPath.read(nr, "$.id")), le, "2027-01-15", "1000000");
        assertThat((String) JsonPath.read(p5, "$.withholdingMethod")).isEqualTo("FLAT_20");
        assertThat(((Number) JsonPath.read(p5, "$.pitAmount")).intValue()).isEqualTo(200000);

        // ---- an employee's own commitment on ESS, and the tax code check (US-PAY-074)
        TestUser hr = PPL.hrAdmin(tenant);
        String personBody = postJson(hr, "/api/v1/people/persons", """
                {"person": {"familyName": "Phạm", "middleName": "Thị", "givenName": "Hà", "birthDate": "1995-05-17",
                            "genderCode": "F", "nationalityCode": "VN"},
                 "identifiers": {"nationalIdType": "CCCD", "nationalId": "001195012345", "ethnicityCode": "KINH",
                                 "taxCode": "0100109106"}}""")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID person = UUID.fromString(JsonPath.read(personBody, "$.id"));
        UUID employment = Ids.newId();
        UUID other = Ids.newId();
        UUID noTaxPerson = PPL.person(tenant, "Đỗ", "Không Mã", LocalDate.of(1990, 1, 1));
        SimulationIT.in(cb, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1, false, "NEW", "TV-" + suffix,
                    "Phạm Thị Hà", JAN1, null, null, "EMPLOYEE", null, null, null, null, null, null, null, null,
                    null, null, List.of()));
            events.publishEvent(new EmployeeHired(tenant, le, noTaxPerson, other, JAN1, false, "NEW",
                    "NT-" + suffix, "Đỗ Không Mã", JAN1, null, null, "EMPLOYEE", null, null, null, null, null, null,
                    null, null, null, null, List.of()));
            return null;
        });
        TestUser self = PPL.userWith(tenant, "SELF", List.of(), PayrollPermissions.PIT_SELF,
                PayrollPermissions.PIT_SUBMIT_SELF);
        PPL.link(self, new PeopleFixtures.Employee(person, employment, null));
        postJson(self, "/api/v1/payroll/pit/ess/commitments", """
                {"employmentId":"%s","taxYear":2027,"estimatedIncome":90000000,"stepUpRef":"forged"}"""
                .formatted(employment))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.payeeKind").value("EMPLOYEE"))
                .andExpect(jsonPath("$.submittedVia").value("ESS"));
        // a client-sent "stepUpRef" is never stored as evidence (no step-up session here: nothing is kept)
        assertThat(ADMIN.queryForList("""
                select step_up_ref from pay.pit_commitment where tenant_id = ? and employment_id = ?""",
                String.class, tenant, employment)).containsOnlyNulls();
        postJson(self, "/api/v1/payroll/pit/ess/commitments", """
                {"employmentId":"%s","taxYear":2027,"estimatedIncome":90000000}""".formatted(other))
                .andExpect(status().isNotFound());
        postJson(cb, "/api/v1/payroll/pit/commitments", """
                {"payeeKind":"EMPLOYEE","employmentId":"%s","taxYear":2027,"estimatedIncome":90000000}"""
                .formatted(other))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("commitment-tax-code-required"));
        mvc.perform(get("/api/v1/payroll/pit/ess/commitments").param("employmentId", employment.toString())
                .with(as(self))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));

        mvc.perform(get("/api/v1/payroll/pit/tax-code-check").param("legalEntityId", le.toString())
                        .param("month", "2027-01-01").with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checked").value(2))
                .andExpect(jsonPath("$.problems.length()").value(1))
                .andExpect(jsonPath("$.problems[0].employmentId").value(other.toString()))
                .andExpect(jsonPath("$.problems[0].code").value("tax-code-missing"));
    }
}
