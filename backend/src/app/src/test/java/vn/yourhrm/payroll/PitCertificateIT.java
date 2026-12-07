package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.PersonTestData;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;
import vn.yourhrm.support.TestObjectStorage;

/**
 * PIT withholding certificates (US-PAY-082, BR-PAY-059/061): a gap-free series per legal entity × symbol, issuing
 * blocked without a valid tax code (no number consumed), employees and casual payees, the data XML, replacement and
 * cancellation keeping the numbers, a closed series, and the UNSIGNED PDF from the tenant's template through Core's
 * document service. Template code / symbol and the XML structure are examples ({@code [verify-legal]}).
 */
class PitCertificateIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final String BASE = "/api/v1/payroll/pit";

    @Autowired
    ApplicationEventPublisher events;

    static int runs;

    @BeforeAll
    static void referenceData() {
        PersonTestData.adminUnits(ADMIN);
    }

    /** A frozen BONUS run of one resident PIT entry. */
    static void entry(UUID tenant, UUID group, UUID period, UUID le, UUID person, UUID employment, String month,
            String taxable, String si, String pit, int dependants, String dependantDeduction) {
        UUID run = ADMIN.queryForObject("""
                insert into pay.payroll_run (tenant_id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, tax_month)
                values (?, ?, ?, ?, ?, '2027-01-01', 'BONUS', cast(? as date)) returning id""", UUID.class,
                tenant, "C-" + (++runs), group, period, le, month);
        UUID snapshot = ADMIN.queryForObject("""
                insert into pay.run_input_snapshot (tenant_id, period_month, run_id, employment_id, calc_seq, payload,
                       payload_sha256, source_versions)
                values (?, '2027-01-01', ?, ?, 1, '{}', ?, '{}') returning id""", UUID.class, tenant, run,
                employment, "0".repeat(64));
        UUID re = ADMIN.queryForObject("""
                insert into pay.run_employee (tenant_id, run_id, employment_id, person_id, legal_entity_id,
                       period_month, chunk_no, calc_seq, input_snapshot_id)
                values (?, ?, ?, ?, ?, '2027-01-01', 1, 1, ?) returning id""", UUID.class, tenant, run, employment,
                person, le, snapshot);
        ADMIN.update("""
                insert into pay.pit_withholding (tenant_id, run_id, run_employee_id, employment_id, person_id,
                       legal_entity_id, tax_month, residency, method, is_family_deduction_applied,
                       gross_taxable_amount, si_deduction_amount, self_deduction_amount, dependant_count,
                       dependant_deduction_amount, assessable_amount, pit_month_total, pit_amount, legal_pack_version)
                values (?, ?, ?, ?, ?, ?, cast(? as date), 'RESIDENT', 'PROGRESSIVE', true, ?, ?, 11000000, ?, ?,
                        0, ?, ?, 1)""", tenant, run, re, employment, person, le, month, new BigDecimal(taxable),
                new BigDecimal(si), (short) dependants, new BigDecimal(dependantDeduction), new BigDecimal(pit),
                new BigDecimal(pit));
        PitLedgerIT.submit(tenant, run);
    }

    /** The shared world: a legal entity, a C&amp;B user, A (tax code on file) and B (none) with frozen runs. */
    record World(UUID tenant, UUID le, UUID le2, TestUser cb, TestUser le2Only, UUID a, UUID ea, UUID b, UUID eb) {
    }

    static World world(MockMvc mvc, ApplicationEventPublisher events, String name) throws Exception {
        UUID tenant = FIX.tenant(name);
        String suffix = tenant.toString().substring(24);
        PersonTestData.codes(ADMIN, tenant);
        TestLegalParameters.define(tenant, "person.tax_code.personal_id_as_tax_code_from", "2025-07-01");
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        PitLedgerIT.pitLaw(tenant);
        UUID role = FIX.role(tenant, "PAY_CERT", false, PayrollPermissions.PIT_DECLARATION,
                PayrollPermissions.PIT_UPDATE, PayrollPermissions.PIT_VIEW, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH,
                CorePermissions.DOCUMENT_TEMPLATE_VIEW, CorePermissions.DOCUMENT_TEMPLATE_MANAGE);
        TestUser cb = FIX.user(tenant, "cb-" + suffix + "@test.local");
        FIX.assign(cb, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser le2Only = FIX.user(tenant, "cb2-" + suffix + "@test.local");
        FIX.assign(le2Only, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);

        String g = mvc.perform(post("/api/v1/payroll/pay-groups").with(as(cb))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"CT","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        mvc.perform(post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate").with(as(cb))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        UUID period = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = '2027-01-01'""",
                UUID.class, tenant, group);
        TestUser hr = PPL.hrAdmin(tenant);
        String pa = mvc.perform(post("/api/v1/people/persons").with(as(hr)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"person": {"familyName": "Nguyễn", "middleName": "Văn", "givenName": "An",
                                            "birthDate": "1990-01-17", "genderCode": "M", "nationalityCode": "VN"},
                                 "identifiers": {"nationalIdType": "CCCD", "nationalId": "001090012345",
                                                 "ethnicityCode": "KINH", "taxCode": "0100109106"}}"""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID a = UUID.fromString(JsonPath.read(pa, "$.id"));
        UUID b = PPL.person(tenant, "Trần", "Bình", LocalDate.of(1992, 2, 2));
        UUID ea = Ids.newId();
        UUID eb = Ids.newId();
        SimulationIT.in(cb, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, a, ea, JAN1, false, "NEW", "CA-" + suffix,
                    "Nguyễn Văn An", JAN1, null, null, "EMPLOYEE", null, null, null, null, null, null, null, null,
                    null, null, List.of()));
            events.publishEvent(new EmployeeHired(tenant, le, b, eb, JAN1, false, "NEW", "CB-" + suffix,
                    "Trần Bình", JAN1, null, null, "EMPLOYEE", null, null, null, null, null, null, null, null, null,
                    null, List.of()));
            return null;
        });
        entry(tenant, group, period, le, a, ea, "2027-01-01", "20000000", "2100000", "650000", 1, "4400000");
        entry(tenant, group, period, le, a, ea, "2027-02-01", "20000000", "2100000", "650000", 1, "4400000");
        entry(tenant, group, period, le, b, eb, "2027-01-01", "10000000", "1050000", "100000", 0, "0");
        return new World(tenant, le, le2, cb, le2Only, a, ea, b, eb);
    }

    ResultActions postJson(TestUser u, String url, String body) throws Exception {
        return mvc.perform(post(url).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    /** Publishes the tenant's certificate template (HTML) in Core. */
    static void template(MockMvc mvc, TestUser u) throws Exception {
        String t = mvc.perform(post("/api/v1/core/document-templates").with(as(u))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"PAY_PIT_CERTIFICATE\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID template = UUID.fromString(JsonPath.read(t, "$.id"));
        String html = """
                <html><body><h1>CHỨNG TỪ KHẤU TRỪ THUẾ TNCN</h1>
                <p>Mẫu {{cert.template_code}} Ký hiệu {{cert.symbol}} Số {{cert.no}} ({{cert.signature_note}})</p>
                <p>{{le.legal_name}} - {{recipient.full_name}} MST {{recipient.tax_code}}</p>
                <p>{{income.kind_vi}} {{income.from_month}} - {{income.to_month}}: {{income.taxable}};
                thuế đã khấu trừ {{income.pit_withheld}}</p></body></html>""";
        String uploaded = mvc.perform(multipart("/api/v1/core/document-templates/" + template + "/versions")
                        .file(new MockMultipartFile("file", "ct.html", "text/html", html.getBytes(StandardCharsets.UTF_8)))
                        .param("validFrom", "2025-01-01").with(as(u)))
                .andReturn().getResponse().getContentAsString();
        UUID version = UUID.fromString(JsonPath.read(uploaded, "$.versions[0].id"));
        mvc.perform(post("/api/v1/core/document-templates/" + template + "/versions/" + version + "/publish")
                .with(as(u))).andExpect(status().isOk());
    }

    @Test
    void certificatesAreNumberedWithoutGapsAndBlockedWithoutATaxCode() throws Exception {
        World w = world(mvc, events, "pay-pit-cert");
        TestUser cb = w.cb();

        // ---- series
        postJson(cb, BASE + "/certificate-series", """
                {"legalEntityId":"%s","templateCode":"CTT56","symbol":"ab 2027"}""".formatted(w.le()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("certificate-symbol-invalid"));
        String s = body(postJson(cb, BASE + "/certificate-series", """
                {"legalEntityId":"%s","templateCode":"CTT56","symbol":"ab/2027/e"}""".formatted(w.le()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.symbol").value("AB/2027/E"))
                .andExpect(jsonPath("$.lastNo").value(0)));
        UUID series = UUID.fromString(JsonPath.read(s, "$.id"));
        postJson(cb, BASE + "/certificate-series", """
                {"legalEntityId":"%s","templateCode":"CTT56","symbol":"AB/2027/E"}""".formatted(w.le()))
                .andExpect(status().isConflict());
        postJson(w.le2Only(), BASE + "/certificate-series", """
                {"legalEntityId":"%s","templateCode":"CTT56","symbol":"X"}""".formatted(w.le()))
                .andExpect(status().isNotFound());

        // ---- B has no tax code: blocked, no number used (BR-PAY-061)
        postJson(cb, BASE + "/certificates", """
                {"seriesId":"%s","recipientKind":"EMPLOYEE","employmentId":"%s","taxYear":2027}"""
                .formatted(series, w.eb()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("certificate-tax-code-invalid"));

        // ---- A: the year's withholding
        String ca = body(postJson(cb, BASE + "/certificates", """
                {"seriesId":"%s","recipientKind":"EMPLOYEE","employmentId":"%s","taxYear":2027,
                 "issueDate":"2028-01-15"}""".formatted(series, w.ea()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.certNo").value(1))
                .andExpect(jsonPath("$.number").value("0000001"))
                .andExpect(jsonPath("$.status").value("ISSUED"))
                .andExpect(jsonPath("$.signatureStatus").value("UNSIGNED"))
                .andExpect(jsonPath("$.taxable").value(40000000))
                .andExpect(jsonPath("$.siDeduction").value(4200000))
                .andExpect(jsonPath("$.pitWithheld").value(1300000))
                .andExpect(jsonPath("$.fromMonth").value("2027-01-01"))
                .andExpect(jsonPath("$.toMonth").value("2027-12-01"))
                .andExpect(jsonPath("$.xmlSha256").isNotEmpty()));
        UUID certA = UUID.fromString(JsonPath.read(ca, "$.id"));
        String xml = body(mvc.perform(get(BASE + "/certificates/" + certA + "/xml").with(as(cb)))
                .andExpect(status().isOk()));
        assertThat(xml).contains("<mauSo>CTT56</mauSo>", "<kyHieu>AB/2027/E</kyHieu>", "<so>0000001</so>",
                "<trangThaiKy>UNSIGNED</trangThaiKy>", "<mst>0101234567</mst>", "<hoTen>Nguyễn Văn An</hoTen>",
                "<mst>0100109106</mst>", "<tongTNCT>40000000</tongTNCT>", "<thueDaKhauTru>1300000</thueDaKhauTru>");
        mvc.perform(get(BASE + "/certificates/" + certA).with(as(w.le2Only()))).andExpect(status().isNotFound());

        // ---- a casual payee (10%)
        String payee = body(postJson(cb, "/api/v1/payroll/casual/payees", """
                {"fullName":"Lê Cộng Tác","idDocType":"CCCD","nationalId":"001090099999","taxCode":"0100109106"}""")
                .andExpect(status().isCreated()));
        UUID payeeId = UUID.fromString(JsonPath.read(payee, "$.id"));
        String pay = body(postJson(cb, "/api/v1/payroll/casual/payments", """
                {"casualPayeeId":"%s","legalEntityId":"%s","paymentDate":"2027-03-10","grossAmount":5000000}"""
                .formatted(payeeId, w.le())).andExpect(status().isCreated()));
        mvc.perform(post("/api/v1/payroll/casual/payments/" + JsonPath.read(pay, "$.id") + "/approve").with(as(cb)))
                .andExpect(status().isOk());
        String cc = body(postJson(cb, BASE + "/certificates", """
                {"seriesId":"%s","recipientKind":"CASUAL","casualPayeeId":"%s","taxYear":2027}"""
                .formatted(series, payeeId))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.certNo").value(2))
                .andExpect(jsonPath("$.recipientName").value("Lê Cộng Tác"))
                .andExpect(jsonPath("$.pitWithheld").value(500000)));
        UUID certC = UUID.fromString(JsonPath.read(cc, "$.id"));
        assertThat(body(mvc.perform(get(BASE + "/certificates/" + certC + "/xml").with(as(cb)))))
                .contains("<khoanTN>Thu nhập vãng lai</khoanTN>", "<soGTTT>001090099999</soGTTT>");

        // ---- replace A's certificate (January only), cancel the casual one: numbers stay used
        String rep = body(postJson(cb, BASE + "/certificates", """
                {"seriesId":"%s","recipientKind":"EMPLOYEE","employmentId":"%s","taxYear":2027,
                 "fromMonth":"2027-01-01","toMonth":"2027-01-31","replacesId":"%s"}"""
                .formatted(series, w.ea(), certA))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.certNo").value(3))
                .andExpect(jsonPath("$.taxable").value(20000000))
                .andExpect(jsonPath("$.replacesId").value(certA.toString())));
        UUID certA2 = UUID.fromString(JsonPath.read(rep, "$.id"));
        mvc.perform(get(BASE + "/certificates/" + certA).with(as(cb)))
                .andExpect(jsonPath("$.status").value("REPLACED"));
        assertThat(body(mvc.perform(get(BASE + "/certificates/" + certA2 + "/xml").with(as(cb)))))
                .contains("<CTuBiThayThe><kyHieu>AB/2027/E</kyHieu><so>0000001</so></CTuBiThayThe>");
        postJson(cb, BASE + "/certificates/" + certC + "/cancel", "{}")
                .andExpect(status().isUnprocessableContent());
        postJson(cb, BASE + "/certificates/" + certC + "/cancel", "{\"reason\":\"Sai kỳ\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelReason").value("Sai kỳ"));
        postJson(cb, BASE + "/certificates/" + certC + "/cancel", "{\"reason\":\"x\"}")
                .andExpect(status().isConflict());
        assertThat(ADMIN.queryForList("""
                select cert_no from pay.pit_certificate where tenant_id = ? and series_id = ? order by cert_no""",
                Integer.class, w.tenant(), series)).containsExactly(1, 2, 3);
        assertThat(ADMIN.queryForObject("select last_no from pay.pit_certificate_series where id = ?", Integer.class,
                series)).isEqualTo(3);
        mvc.perform(get(BASE + "/certificates").param("legalEntityId", w.le().toString())
                        .param("employmentId", w.ea().toString()).with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));

        // ---- the UNSIGNED PDF through Core's template
        postJson(cb, BASE + "/certificates/" + certA2 + "/pdf", "{}")
                .andExpect(status().isUnprocessableContent());
        mvc.perform(get(BASE + "/certificates/" + certA2 + "/pdf").with(as(cb))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("certificate-pdf-missing"));
        template(mvc, cb);
        String withPdf = body(postJson(cb, BASE + "/certificates/" + certA2 + "/pdf", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pdfDocumentId").isNotEmpty())
                .andExpect(jsonPath("$.signatureStatus").value("UNSIGNED")));
        UUID doc = UUID.fromString(JsonPath.read(withPdf, "$.pdfDocumentId"));
        String key = ADMIN.queryForObject("""
                select dv.object_key from core.document_version dv where dv.tenant_id = ? and dv.document_id = ?""",
                String.class, w.tenant(), doc);
        assertThat(ADMIN.queryForObject("select owner_entity_type from core.document where id = ?", String.class, doc))
                .isEqualTo("pay.pit_certificate");
        try (PDDocument d = Loader.loadPDF(new TestObjectStorage().get(w.tenant(), key))) {
            String text = new PDFTextStripper().getText(d).replaceAll("\\R", " ");
            assertThat(text).contains("AB/2027/E").contains("0000003").contains("Nguyễn Văn An")
                    .contains("0100109106").contains("20.000.000").contains("Chưa ký số");
        }
        mvc.perform(get(BASE + "/certificates/" + certA2 + "/pdf").with(as(cb))).andExpect(status().isOk())
                .andExpect(jsonPath("$.url").isNotEmpty());

        // ---- a closed series issues nothing
        mvc.perform(post(BASE + "/certificate-series/" + series + "/close").with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));
        postJson(cb, BASE + "/certificates", """
                {"seriesId":"%s","recipientKind":"EMPLOYEE","employmentId":"%s","taxYear":2027}"""
                .formatted(series, w.ea()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("certificate-series-closed"));
    }
}
