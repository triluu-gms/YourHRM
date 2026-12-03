package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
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
 * The 05/QTT-TNCN return with its annexes (US-PAY-081, BR-PAY-057, NFR-PAY-010): 05-1 for the authorised employee
 * (recalculated) and the one who did not authorise, 05-2 for a non-resident employee and a casual payee, 05-3 for the
 * authorised employee's dependant; indicators reconciled with the 05/KK returns; XML with the individuals' tax codes
 * read from People at export, validated and hashed; submitted; a supplementary finalisation after export whose
 * changed adjustment is PENDING. Form codes, versions and the annex structure are examples ({@code [verify-legal]}).
 */
class PitQttIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final String BASE = "/api/v1/payroll/pit/finalisations";

    @Autowired
    ApplicationEventPublisher events;

    int runs;

    @BeforeAll
    static void referenceData() {
        PersonTestData.adminUnits(ADMIN);
    }

    /** A frozen BONUS run of one PIT entry. */
    void entry(UUID tenant, UUID group, UUID period, UUID le, UUID person, UUID employment, String month,
            String residency, String method, String taxable, String pit) {
        UUID run = ADMIN.queryForObject("""
                insert into pay.payroll_run (tenant_id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, tax_month)
                values (?, ?, ?, ?, ?, '2027-01-01', 'BONUS', cast(? as date)) returning id""", UUID.class,
                tenant, "Q-" + (++runs), group, period, le, month);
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
                       legal_entity_id, tax_month, residency, method, gross_taxable_amount, pit_month_total,
                       pit_amount, legal_pack_version)
                values (?, ?, ?, ?, ?, ?, cast(? as date), ?, ?, ?, ?, ?, 1)""", tenant, run, re, employment, person,
                le, month, residency, method, new BigDecimal(taxable), new BigDecimal(pit), new BigDecimal(pit));
        PitLedgerIT.submit(tenant, run);
    }

    ResultActions postJson(TestUser u, String url, String body) throws Exception {
        return mvc.perform(post(url).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    static List<Map<String, Object>> lines(String body, String annex) {
        return JsonPath.read(body, "$.lines[?(@.annexCode == '" + annex + "')]");
    }

    static long n(Object v) {
        return ((Number) v).longValue();
    }

    @Test
    void theReturnWithItsAnnexesIsExportedAndSupplemented() throws Exception {
        UUID tenant = FIX.tenant("pay-05qtt");
        String suffix = tenant.toString().substring(24);
        PersonTestData.codes(ADMIN, tenant);
        TestLegalParameters.define(tenant, "person.tax_code.personal_id_as_tax_code_from", "2025-07-01");
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        PitLedgerIT.pitLaw(tenant);
        TestLegalParameters.define(tenant, "PIT.FORM_VERSION", Map.of(
                "05_KK", Map.of("version", "2.5.3", "formId", "953"),
                "05_QTT", Map.of("version", "2.6.0", "formId", "864")));
        ADMIN.update("update core.legal_entity_version set tax_authority_code = '10101' where legal_entity_id = ?",
                le);
        UUID role = FIX.role(tenant, "PAY_QTT2", false, PayrollPermissions.PIT_DECLARATION,
                PayrollPermissions.PIT_UPDATE, PayrollPermissions.PIT_VIEW, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH);
        TestUser cb = FIX.user(tenant, "cb-" + suffix + "@test.local");
        FIX.assign(cb, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser le2Only = FIX.user(tenant, "cb2-" + suffix + "@test.local");
        FIX.assign(le2Only, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);

        String g = body(postJson(cb, "/api/v1/payroll/pay-groups", """
                {"code":"QT2","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le))
                .andExpect(status().isCreated()));
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        mvc.perform(post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate").with(as(cb))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        UUID period = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = '2027-01-01'""",
                UUID.class, tenant, group);

        // A (authorised, tax code on file in People), B (did not authorise), D (non-resident, 20%)
        TestUser hr = PPL.hrAdmin(tenant);
        String pa = body(postJson(hr, "/api/v1/people/persons", """
                {"person": {"familyName": "Nguyễn", "middleName": "Văn", "givenName": "An", "birthDate": "1990-01-17",
                            "genderCode": "M", "nationalityCode": "VN"},
                 "identifiers": {"nationalIdType": "CCCD", "nationalId": "001090012345", "ethnicityCode": "KINH",
                                 "taxCode": "0100109106"}}""").andExpect(status().isCreated()));
        UUID a = UUID.fromString(JsonPath.read(pa, "$.id"));
        UUID b = PPL.person(tenant, "Trần", "Bình", LocalDate.of(1992, 2, 2));
        UUID d = PPL.person(tenant, "Smith", "John", LocalDate.of(1980, 3, 3));
        UUID ea = Ids.newId();
        UUID eb = Ids.newId();
        UUID ed = Ids.newId();
        SimulationIT.in(cb, () -> {
            int i = 0;
            for (UUID[] pe : List.of(new UUID[] {a, ea}, new UUID[] {b, eb}, new UUID[] {d, ed})) {
                events.publishEvent(new EmployeeHired(tenant, le, pe[0], pe[1], JAN1, false, "NEW",
                        "QX" + (++i) + "-" + suffix, "NV " + i, JAN1, null, null, "EMPLOYEE", null, null, null, null,
                        null, null, null, null, null, null, List.of()));
            }
            return null;
        });
        entry(tenant, group, period, le, a, ea, "2027-01-01", "RESIDENT", "PROGRESSIVE", "20000000", "650000");
        entry(tenant, group, period, le, b, eb, "2027-02-01", "RESIDENT", "PROGRESSIVE", "30000000", "1685000");
        entry(tenant, group, period, le, d, ed, "2027-02-01", "NON_RESIDENT", "FLAT_20", "10000000", "2000000");
        ADMIN.update("""
                insert into pay.ext_hr_dependant_claim (tenant_id, dependant_id, employment_id, person_id, from_month,
                       to_month, relationship_code)
                values (?, ?, ?, ?, '2026-06-01', null, 'CHILD')""", tenant, Ids.newId(), ea, a);
        ADMIN.update("""
                insert into pay.pit_finalisation_auth (tenant_id, employment_id, person_id, legal_entity_id, tax_year,
                       is_eligible, as_of_date, status, signed_at, signed_via)
                values (?, ?, ?, ?, 2027, true, '2028-01-15', 'AUTHORISED', now(), 'ESS')""", tenant, ea, a, le);
        // a casual payee paid 5,000,000 in February (10%)
        String payee = body(postJson(cb, "/api/v1/payroll/casual/payees", """
                {"fullName":"Lê Cộng Tác","idDocType":"CCCD","nationalId":"001090099999","taxCode":"0100109106"}""")
                .andExpect(status().isCreated()));
        UUID payeeId = UUID.fromString(JsonPath.read(payee, "$.id"));
        String pay = body(postJson(cb, "/api/v1/payroll/casual/payments", """
                {"casualPayeeId":"%s","legalEntityId":"%s","paymentDate":"2027-02-10","grossAmount":5000000}"""
                .formatted(payeeId, le)).andExpect(status().isCreated()));
        mvc.perform(post("/api/v1/payroll/casual/payments/" + JsonPath.read(pay, "$.id") + "/approve").with(as(cb)))
                .andExpect(status().isOk());
        // the 05/KK returns of January and February
        for (String m : List.of("2027-01-01", "2027-02-01")) {
            String kk = body(mvc.perform(post("/api/v1/payroll/pit/declarations/generate")
                    .param("legalEntityId", le.toString()).param("month", m).with(as(cb))).andExpect(status().isOk()));
            mvc.perform(get("/api/v1/payroll/pit/declarations/" + JsonPath.read(kk, "$.id") + "/xml").with(as(cb)))
                    .andExpect(status().isOk());
        }

        // ---- calculation: the annexes
        String calc = body(mvc.perform(post(BASE + "/calculate").param("legalEntityId", le.toString())
                .param("taxYear", "2027").with(as(cb))).andExpect(status().isOk())
                .andExpect(jsonPath("$.employees").value(1)));
        UUID id = UUID.fromString(JsonPath.read(calc, "$.id"));
        List<Map<String, Object>> r1 = lines(calc, "05_1");
        assertThat(r1).hasSize(2);
        Map<String, Object> lb = r1.stream().filter(l -> eb.toString().equals(l.get("employmentId"))).findFirst()
                .orElseThrow();
        assertThat(lb.get("authorised")).isEqualTo(false);
        assertThat(n(lb.get("taxable"))).isEqualTo(30_000_000L);
        assertThat(n(lb.get("pitWithheld"))).isEqualTo(1_685_000L);
        assertThat(lb.get("refund")).isNull();
        List<Map<String, Object>> r2 = lines(calc, "05_2");
        assertThat(r2).hasSize(2);
        assertThat(r2).anySatisfy(l -> {
            assertThat(l.get("employmentId")).isEqualTo(ed.toString());
            assertThat(l.get("nonResident")).isEqualTo(true);
            assertThat(n(l.get("pitWithheld"))).isEqualTo(2_000_000L);
        });
        assertThat(r2).anySatisfy(l -> {
            assertThat(l.get("casualPayeeId")).isEqualTo(payeeId.toString());
            assertThat(l.get("nonResident")).isEqualTo(false);
            assertThat(n(l.get("taxable"))).isEqualTo(5_000_000L);
        });
        List<Map<String, Object>> r3 = lines(calc, "05_3");
        assertThat(r3).hasSize(1);
        assertThat(r3.getFirst().get("relationshipCode")).isEqualTo("CHILD");
        assertThat(r3.getFirst().get("fromMonth")).isEqualTo("2027-01");
        assertThat(r3.getFirst().get("dependantMonths")).isEqualTo(12);

        // not exportable before approval
        mvc.perform(get(BASE + "/" + id + "/xml").with(as(cb))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("finalisation-not-approved"));
        mvc.perform(post(BASE + "/" + id + "/approve").with(as(cb))).andExpect(status().isOk());

        // ---- indicators and the reconciliation with 05/KK
        String ret = body(mvc.perform(get(BASE + "/" + id + "/return").with(as(cb))).andExpect(status().isOk()));
        Map<String, Number> v = new java.util.HashMap<>();
        JsonPath.<List<Map<String, Object>>>read(ret, "$.indicators")
                .forEach(i -> v.put((String) i.get("name"), (Number) i.get("value")));
        assertThat(v.get("HEADCOUNT_TOTAL").intValue()).isEqualTo(4);
        assertThat(v.get("HEADCOUNT_RESIDENT_CONTRACT").intValue()).isEqualTo(2);
        assertThat(v.get("AUTHORISED").intValue()).isEqualTo(1);
        assertThat(v.get("TAXABLE_TOTAL").longValue()).isEqualTo(65_000_000L);
        assertThat(v.get("PIT_TOTAL").longValue()).isEqualTo(4_835_000L);
        assertThat(v.get("PIT_AUTHORISED_REFUND").longValue()).isEqualTo(650_000L);
        assertThat(n(JsonPath.read(ret, "$.reconciliation.kkTaxable"))).isEqualTo(65_000_000L);
        assertThat(n(JsonPath.read(ret, "$.reconciliation.taxableDifference"))).isZero();
        assertThat(n(JsonPath.read(ret, "$.reconciliation.pitDifference"))).isZero();
        assertThat(JsonPath.<List<String>>read(ret, "$.reconciliation.monthsWithoutReturn")).hasSize(10);
        assertThat(JsonPath.<List<String>>read(ret, "$.notes")).anyMatch(s -> s.startsWith("kk-months-without-return"));
        mvc.perform(get(BASE + "/" + id + "/return").with(as(le2Only))).andExpect(status().isNotFound());

        // ---- XML: identities from People / the payee register, validated, hashed, EXPORTED
        String xml = body(mvc.perform(get(BASE + "/" + id + "/xml").with(as(cb))).andExpect(status().isOk()));
        assertThat(xml).contains("<maTKhai>864</maTKhai>", "<pbanTKhaiXML>2.6.0</pbanTKhaiXML>",
                "<loaiTKhai>C</loaiTKhai>", "<kyKKhai>2027</kyKKhai>", "<mst>0101234567</mst>",
                "<ct21>4</ct21>", "<hoTen>Nguyễn Văn An</hoTen>", "<mst>0100109106</mst>",
                "<uyQuyenQT>1</uyQuyenQT>", "<thueHoanTra>650000</thueHoanTra>", "<hoTen>Lê Cộng Tác</hoTen>",
                "<soGTTT>001090099999</soGTTT>", "<khongCuTru>1</khongCuTru>", "<quanHe>CHILD</quanHe>");
        String exported = body(mvc.perform(get(BASE + "/" + id).with(as(cb))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EXPORTED"))
                .andExpect(jsonPath("$.formVersion").value("2.6.0"))
                .andExpect(jsonPath("$.xmlSha256").isNotEmpty()));
        assertThat(JsonPath.<String>read(exported, "$.exportedAt")).isNotBlank();
        mvc.perform(get(BASE + "/" + id + "/xml").with(as(cb))).andExpect(status().isOk()); // again
        postJson(cb, BASE + "/" + id + "/submitted", "{\"submissionRef\":\"11320280315000001\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.submissionRef").value("11320280315000001"));
        postJson(cb, BASE + "/" + id + "/submitted", "{}").andExpect(status().isConflict());

        // ---- a correction after submission: a supplementary finalisation with the full figures
        entry(tenant, group, period, le, a, ea, "2027-03-01", "RESIDENT", "PROGRESSIVE", "10000000", "100000");
        String sup = body(mvc.perform(post(BASE + "/calculate").param("legalEntityId", le.toString())
                        .param("taxYear", "2027").with(as(cb))).andExpect(status().isOk())
                .andExpect(jsonPath("$.supplementary").value(true))
                .andExpect(jsonPath("$.supplementSeq").value(1))
                .andExpect(jsonPath("$.status").value("CALCULATED")));
        UUID supId = UUID.fromString(JsonPath.read(sup, "$.id"));
        assertThat(supId).isNotEqualTo(id);
        String supApproved = body(mvc.perform(post(BASE + "/" + supId + "/approve").with(as(cb)))
                .andExpect(status().isOk()));
        Map<String, Object> la = lines(supApproved, "05_1").stream()
                .filter(l -> ea.toString().equals(l.get("employmentId"))).findFirst().orElseThrow();
        assertThat(n(la.get("refund"))).isEqualTo(750_000L);
        assertThat(n(la.get("previousRefund"))).isEqualTo(650_000L);
        assertThat(la.get("adjustmentStatus")).isEqualTo("PENDING");
        assertThat(body(mvc.perform(get(BASE + "/" + supId + "/xml").with(as(cb))).andExpect(status().isOk())))
                .contains("<loaiTKhai>B</loaiTKhai>", "<soLan>1</soLan>", "<thueHoanTra>750000</thueHoanTra>");
        mvc.perform(get(BASE).param("legalEntityId", le.toString()).param("taxYear", "2027").with(as(cb)))
                .andExpect(jsonPath("$.id").value(supId.toString()));
    }
}
