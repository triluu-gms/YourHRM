package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * 05/KK-TNCN returns (US-PAY-078, BR-PAY-056): the indicators of a month from the frozen PIT ledger and the approved
 * casual payments, the legal entity's tax code / tax authority / filing frequency from Core, the XML validated against
 * the form schema, supplementary returns after export, a quarterly filer. Indicator codes and form version are BRD /
 * TT 80 examples ({@code [verify-legal]}).
 */
class PitDeclarationIT extends IntegrationTest {

    @Autowired
    ApplicationEventPublisher events;

    int runs;

    /** A run of the employee with one PIT entry; SUBMITTED (frozen) unless {@code draft}. */
    void entry(UUID tenant, UUID group, UUID period, UUID le, UUID person, UUID employment, String residency,
            String method, String taxable, String pit, boolean draft) {
        UUID run = ADMIN.queryForObject("""
                insert into pay.payroll_run (tenant_id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, tax_month)
                values (?, ?, ?, ?, ?, '2027-01-01', 'BONUS', '2027-02-01') returning id""", UUID.class,
                tenant, "R-" + (++runs), group, period, le);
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
                values (?, ?, ?, ?, ?, ?, '2027-02-01', ?, ?, ?, ?, ?, 1)""", tenant, run, re, employment, person, le,
                residency, method, new BigDecimal(taxable), new BigDecimal(pit), new BigDecimal(pit));
        if (!draft) {
            PitLedgerIT.submit(tenant, run);
        }
    }

    String json(org.springframework.test.web.servlet.ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void monthlyAndQuarterlyReturnsFromTheLedger() throws Exception {
        UUID tenant = FIX.tenant("pay-05kk");
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        PitLedgerIT.pitLaw(tenant);
        UUID role = FIX.role(tenant, "PAY_DECL", false, PayrollPermissions.PIT_DECLARATION,
                PayrollPermissions.PIT_UPDATE, PayrollPermissions.PIT_VIEW, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH);
        TestUser cb = FIX.user(tenant, "cb-" + suffix + "@test.local");
        FIX.assign(cb, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser le2Only = FIX.user(tenant, "cb2-" + suffix + "@test.local");
        FIX.assign(le2Only, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);

        String g = json(mvc.perform(post("/api/v1/payroll/pay-groups").with(as(cb))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"code":"KK","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                         "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andExpect(status().isCreated()));
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        mvc.perform(post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate").with(as(cb))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        UUID period = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = '2027-01-01'""",
                UUID.class, tenant, group);

        UUID a = Ids.newId();
        UUID b = Ids.newId();
        UUID c = Ids.newId();
        UUID ea = Ids.newId();
        UUID eb = Ids.newId();
        UUID ec = Ids.newId();
        SimulationIT.in(cb, () -> {
            int i = 0;
            for (UUID[] pe : List.of(new UUID[] {a, ea}, new UUID[] {b, eb}, new UUID[] {c, ec})) {
                events.publishEvent(new EmployeeHired(tenant, le, pe[0], pe[1], PitLedgerIT.JAN1, false, "NEW",
                        "KK" + (++i) + "-" + suffix, "NV " + i, PitLedgerIT.JAN1, null, null, "EMPLOYEE", null, null,
                        null, null, null, null, null, null, null, null, List.of()));
            }
            return null;
        });
        entry(tenant, group, period, le, a, ea, "RESIDENT", "PROGRESSIVE", "30000000", "1685000", false);
        entry(tenant, group, period, le, b, eb, "NON_RESIDENT", "FLAT_20", "10000000", "2000000", false);
        entry(tenant, group, period, le, c, ec, "RESIDENT", "PROGRESSIVE", "8000000", "0", false);
        entry(tenant, group, period, le, a, ea, "RESIDENT", "PROGRESSIVE", "99000000", "9900000", true); // DRAFT

        // casual income: one approved 10% payment, one still in draft
        String payee = json(mvc.perform(post("/api/v1/payroll/casual/payees").with(as(cb))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"fullName":"Cộng Tác Viên","idDocType":"CCCD","nationalId":"001090099999"}"""))
                .andExpect(status().isCreated()));
        String pay = json(mvc.perform(post("/api/v1/payroll/casual/payments").with(as(cb))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"casualPayeeId":"%s","legalEntityId":"%s","paymentDate":"2027-02-10","grossAmount":5000000}"""
                        .formatted(JsonPath.read(payee, "$.id"), le))).andExpect(status().isCreated()));
        mvc.perform(post("/api/v1/payroll/casual/payments/" + JsonPath.read(pay, "$.id") + "/approve").with(as(cb)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/payroll/casual/payments").with(as(cb)).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"casualPayeeId":"%s","legalEntityId":"%s","paymentDate":"2027-02-20","grossAmount":3000000}"""
                        .formatted(JsonPath.read(payee, "$.id"), le))).andExpect(status().isCreated());

        // Core attributes and the form version are required
        mvc.perform(post("/api/v1/payroll/pit/declarations/generate").param("legalEntityId", le.toString())
                        .param("month", "2027-02-01").with(as(cb)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("tax-authority-missing"));
        ADMIN.update("update core.legal_entity_version set tax_authority_code = '10101' where legal_entity_id in (?, ?)",
                le, le2);
        mvc.perform(post("/api/v1/payroll/pit/declarations/generate").param("legalEntityId", le.toString())
                        .param("month", "2027-02-01").with(as(cb)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("form-version-missing"));
        TestLegalParameters.define(tenant, "PIT.FORM_VERSION",
                Map.of("05_KK", Map.of("version", "2.5.3", "formId", "953")));
        mvc.perform(post("/api/v1/payroll/pit/declarations/generate").param("legalEntityId", le.toString())
                .param("month", "2027-02-01").with(as(le2Only))).andExpect(status().isNotFound());

        String gen = json(mvc.perform(post("/api/v1/payroll/pit/declarations/generate")
                        .param("legalEntityId", le.toString()).param("month", "2027-02-15").with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("GENERATED"))
                .andExpect(jsonPath("$.periodType").value("MONTH"))
                .andExpect(jsonPath("$.periodStart").value("2027-02-01"))
                .andExpect(jsonPath("$.leTaxCode").value("0101234567"))
                .andExpect(jsonPath("$.taxAuthorityCode").value("10101"))
                .andExpect(jsonPath("$.formVersion").value("2.5.3"))
                .andExpect(jsonPath("$.supplementary").value(false))
                .andExpect(jsonPath("$.headcount").value(4))
                .andExpect(jsonPath("$.pitTotal").value(4185000))
                .andExpect(jsonPath("$.notes[0]").value("casual-payments-not-approved: 1")));
        Map<String, Number> v = new java.util.HashMap<>();
        JsonPath.<List<Map<String, Object>>>read(gen, "$.indicators")
                .forEach(i -> v.put((String) i.get("code"), (Number) i.get("value")));
        assertThat(v.get("ct21").intValue()).isEqualTo(4);  // A, B, C, casual payee
        assertThat(v.get("ct22").intValue()).isEqualTo(2);  // A, C
        assertThat(v.get("ct23").intValue()).isEqualTo(3);
        assertThat(v.get("ct24").intValue()).isEqualTo(2);  // A, casual
        assertThat(v.get("ct25").intValue()).isEqualTo(1);  // B
        assertThat(v.get("ct26").longValue()).isEqualTo(53000000L);
        assertThat(v.get("ct27").longValue()).isEqualTo(43000000L);
        assertThat(v.get("ct28").longValue()).isEqualTo(10000000L);
        assertThat(v.get("ct30").longValue()).isEqualTo(45000000L);
        assertThat(v.get("ct33").longValue()).isEqualTo(4185000L);
        assertThat(v.get("ct34").longValue()).isEqualTo(2185000L);
        assertThat(v.get("ct35").longValue()).isEqualTo(2000000L);
        UUID id = UUID.fromString(JsonPath.read(gen, "$.id"));

        // regenerated in place while not exported
        mvc.perform(post("/api/v1/payroll/pit/declarations/generate").param("legalEntityId", le.toString())
                        .param("month", "2027-02-01").with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id.toString()));
        mvc.perform(post("/api/v1/payroll/pit/declarations/" + id + "/submitted").with(as(cb)))
                .andExpect(status().isConflict());

        // XML: validated, hashed, EXPORTED
        String xml = mvc.perform(get("/api/v1/payroll/pit/declarations/" + id + "/xml").with(as(cb)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(xml).contains("<maTKhai>953</maTKhai>", "<loaiTKhai>C</loaiTKhai>", "<kieuKy>M</kieuKy>",
                "<kyKKhai>2/2027</kyKKhai>", "<maCQTNoiNop>10101</maCQTNoiNop>", "<mst>0101234567</mst>",
                "<tenNNT>Pháp nhân LE1</tenNNT>", "<ct21>4</ct21>", "<ct33>4185000</ct33>");
        mvc.perform(get("/api/v1/payroll/pit/declarations/" + id).with(as(cb)))
                .andExpect(jsonPath("$.status").value("EXPORTED"))
                .andExpect(jsonPath("$.xmlSha256").isNotEmpty());
        mvc.perform(post("/api/v1/payroll/pit/declarations/" + id + "/cancel").with(as(cb)))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/payroll/pit/declarations/" + id + "/submitted").with(as(cb))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"submissionRef\":\"11320270215000001\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.submissionRef").value("11320270215000001"));

        // after export, a regeneration is a supplementary return with the full figures
        String sup = json(mvc.perform(post("/api/v1/payroll/pit/declarations/generate")
                        .param("legalEntityId", le.toString()).param("month", "2027-02-01").with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supplementary").value(true))
                .andExpect(jsonPath("$.supplementSeq").value(1))
                .andExpect(jsonPath("$.pitTotal").value(4185000)));
        UUID supId = UUID.fromString(JsonPath.read(sup, "$.id"));
        assertThat(mvc.perform(get("/api/v1/payroll/pit/declarations/" + supId + "/xml").with(as(cb)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("<loaiTKhai>B</loaiTKhai>", "<soLan>1</soLan>");
        mvc.perform(get("/api/v1/payroll/pit/declarations").param("legalEntityId", le.toString())
                        .param("taxYear", "2027").with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));

        // a quarterly filer: the month falls in its quarter
        ADMIN.update("update core.legal_entity_version set pit_declaration_frequency = 'QUARTERLY' "
                + "where legal_entity_id = ?", le2);
        String q = json(mvc.perform(post("/api/v1/payroll/pit/declarations/generate")
                        .param("legalEntityId", le2.toString()).param("month", "2027-05-01").with(as(le2Only)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.periodType").value("QUARTER"))
                .andExpect(jsonPath("$.periodStart").value("2027-04-01"))
                .andExpect(jsonPath("$.periodEnd").value("2027-06-30"))
                .andExpect(jsonPath("$.headcount").value(0)));
        UUID qid = UUID.fromString(JsonPath.read(q, "$.id"));
        assertThat(mvc.perform(get("/api/v1/payroll/pit/declarations/" + qid + "/xml").with(as(le2Only)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("<kieuKy>Q</kieuKy>", "<kyKKhai>2/2027</kyKKhai>");
        mvc.perform(get("/api/v1/payroll/pit/declarations/" + id).with(as(le2Only)))
                .andExpect(status().isNotFound());
    }
}
