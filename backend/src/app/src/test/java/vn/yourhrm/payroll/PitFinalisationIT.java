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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Year-end PIT recalculation of authorised employees (US-PAY-080, BR-PAY-057): the income of frozen runs and of the
 * opening balances before go-live, dependants' registered months, the annual schedule (the SimulationIT pack: 7
 * brackets, 11,000,000 self, 4,400,000 per dependant, BRD examples {@code [verify-legal]}); refunds and extra
 * withholding per employee, recalculated in place, approved when it still matches the authorisations, then settled.
 */
class PitFinalisationIT extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final String BASE = "/api/v1/payroll/pit/finalisations";

    @Autowired
    ApplicationEventPublisher events;

    int runs;

    /** A frozen BONUS run of the employee for one tax month. */
    UUID entry(UUID tenant, UUID group, UUID period, UUID le, UUID person, UUID employment, String month,
            String taxable, String pit) {
        UUID run = ADMIN.queryForObject("""
                insert into pay.payroll_run (tenant_id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, tax_month)
                values (?, ?, ?, ?, ?, '2027-01-01', 'BONUS', cast(? as date)) returning id""", UUID.class,
                tenant, "QT-" + (++runs), group, period, le, month);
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
                values (?, ?, ?, ?, ?, ?, cast(? as date), 'RESIDENT', 'PROGRESSIVE', ?, ?, ?, 1)""", tenant, run, re,
                employment, person, le, month, new BigDecimal(taxable), new BigDecimal(pit), new BigDecimal(pit));
        PitLedgerIT.submit(tenant, run);
        return run;
    }

    void opening(UUID tenant, UUID le, UUID employment, String month, String code, String amount) {
        ADMIN.update("""
                insert into pay.ytd_balance (tenant_id, employment_id, legal_entity_id, tax_year, balance_month,
                       balance_code, amount, source, import_job_id)
                values (?, ?, ?, 2027, cast(? as date), ?, ?, 'OPENING', ?)""", tenant, employment, le, month, code,
                new BigDecimal(amount), Ids.newId());
    }

    void authorisation(UUID tenant, UUID le, UUID person, UUID employment, String status) {
        ADMIN.update("""
                insert into pay.pit_finalisation_auth (tenant_id, employment_id, person_id, legal_entity_id, tax_year,
                       is_eligible, as_of_date, status, signed_at, signed_via)
                values (?, ?, ?, ?, 2027, true, '2028-01-15', ?, case when ? = 'AUTHORISED' then now() end,
                        case when ? = 'AUTHORISED' then 'ESS' end)""",
                tenant, employment, person, le, status, status, status);
    }

    ResultActions postJson(TestUser u, String url, String body) throws Exception {
        return mvc.perform(post(url).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static Map<String, Object> line(String body, UUID employment) {
        return JsonPath.<List<Map<String, Object>>>read(body, "$.lines[?(@.employmentId == '" + employment + "')]")
                .getFirst();
    }

    static long amount(Map<String, Object> line, String field) {
        return ((Number) line.get(field)).longValue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void authorisedEmployeesAreRecalculatedForTheYear() throws Exception {
        UUID tenant = FIX.tenant("pay-pit-final");
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        PitLedgerIT.pitLaw(tenant);
        UUID role = FIX.role(tenant, "PAY_QTT", false, PayrollPermissions.PIT_DECLARATION,
                PayrollPermissions.PIT_UPDATE, PayrollPermissions.PIT_VIEW, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH);
        TestUser cb = FIX.user(tenant, "cb-" + suffix + "@test.local");
        FIX.assign(cb, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser le2Only = FIX.user(tenant, "cb2-" + suffix + "@test.local");
        FIX.assign(le2Only, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);

        String g = mvc.perform(post("/api/v1/payroll/pay-groups").with(as(cb))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"QT","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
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
                events.publishEvent(new EmployeeHired(tenant, le, pe[0], pe[1], JAN1, false, "NEW",
                        "QT" + (++i) + "-" + suffix, "NV " + i, JAN1, null, null, "EMPLOYEE", null, null, null, null,
                        null, null, null, null, null, null, List.of()));
            }
            return null;
        });
        // A: January and February before go-live (opening balances), March and a big April from runs
        opening(tenant, le, ea, "2027-01-01", "TAXABLE", "20000000");
        opening(tenant, le, ea, "2027-01-01", "PIT_WITHHELD", "650000");
        opening(tenant, le, ea, "2027-02-01", "TAXABLE", "20000000");
        opening(tenant, le, ea, "2027-02-01", "PIT_WITHHELD", "650000");
        UUID marchRun = entry(tenant, group, period, le, a, ea, "2027-03-01", "20000000", "650000");
        entry(tenant, group, period, le, a, ea, "2027-04-01", "60000000", "9000000");
        // B: one month of 300M with nothing withheld, a dependant registered for the whole year
        entry(tenant, group, period, le, b, eb, "2027-01-01", "300000000", "0");
        ADMIN.update("""
                insert into pay.ext_hr_dependant_claim (tenant_id, dependant_id, employment_id, person_id, from_month,
                       to_month)
                values (?, ?, ?, ?, '2027-01-01', null)""", tenant, Ids.newId(), eb, b);
        authorisation(tenant, le, a, ea, "AUTHORISED");
        authorisation(tenant, le, b, eb, "AUTHORISED");
        authorisation(tenant, le, c, ec, "PENDING");

        // the legal entity's tax authority is required; another legal entity's user does not see it
        mvc.perform(post(BASE + "/calculate").param("legalEntityId", le.toString()).param("taxYear", "2027")
                        .with(as(cb)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("tax-authority-missing"));
        ADMIN.update("update core.legal_entity_version set tax_authority_code = '10101' where legal_entity_id = ?",
                le);
        mvc.perform(post(BASE + "/calculate").param("legalEntityId", le.toString()).param("taxYear", "2027")
                .with(as(le2Only))).andExpect(status().isNotFound());

        String calc = mvc.perform(post(BASE + "/calculate").param("legalEntityId", le.toString())
                        .param("taxYear", "2027").with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CALCULATED"))
                .andExpect(jsonPath("$.employees").value(2))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        UUID id = UUID.fromString(JsonPath.read(calc, "$.id"));
        // A: 120M taxable against 12 x 11M self deduction -> nothing due; 10,950,000 withheld is refunded
        Map<String, Object> la = line(calc, ea);
        assertThat(amount(la, "taxable")).isEqualTo(120_000_000L);
        assertThat(amount(la, "familyDeduction")).isEqualTo(132_000_000L);
        assertThat(amount(la, "pitDue")).isZero();
        assertThat(amount(la, "pitWithheld")).isEqualTo(10_950_000L);
        assertThat(amount(la, "refund")).isEqualTo(10_950_000L);
        assertThat(amount(la, "payable")).isZero();
        assertThat((List<String>) la.get("missingMonths")).hasSize(8).first().isEqualTo("2027-05");
        // B: 300M - 132M - 12 x 4.4M = 115.2M; annual schedule 60M x 5% + 55.2M x 10% = 8,520,000 more
        Map<String, Object> lb = line(calc, eb);
        assertThat(lb.get("dependantMonths")).isEqualTo(12);
        assertThat(amount(lb, "assessable")).isEqualTo(115_200_000L);
        assertThat(amount(lb, "pitDue")).isEqualTo(8_520_000L);
        assertThat(amount(lb, "payable")).isEqualTo(8_520_000L);
        assertThat(((Number) JsonPath.read(calc, "$.refundTotal")).longValue()).isEqualTo(10_950_000L);
        assertThat(((Number) JsonPath.read(calc, "$.payableTotal")).longValue()).isEqualTo(8_520_000L);

        // an authorisation given since the calculation makes it stale; recalculating keeps the same finalisation
        ADMIN.update("""
                update pay.pit_finalisation_auth set status = 'AUTHORISED', signed_at = now(), signed_via = 'ADMIN'
                 where tenant_id = ? and employment_id = ?""", tenant, ec);
        mvc.perform(post(BASE + "/" + id + "/approve").with(as(cb)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("finalisation-stale"));
        String again = mvc.perform(post(BASE + "/calculate").param("legalEntityId", le.toString())
                        .param("taxYear", "2027").with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.employees").value(3))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat((List<String>) line(again, ec).get("notes")).anyMatch(n -> n.startsWith("no-income"));

        String approved = mvc.perform(post(BASE + "/" + id + "/approve").with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(line(approved, ea).get("adjustmentStatus")).isEqualTo("PENDING");
        assertThat(line(approved, eb).get("adjustmentStatus")).isEqualTo("PENDING");
        assertThat(line(approved, ec).get("adjustmentStatus")).isEqualTo("NONE");
        mvc.perform(post(BASE + "/calculate").param("legalEntityId", le.toString()).param("taxYear", "2027")
                        .with(as(cb)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("finalisation-approved"));
        mvc.perform(post(BASE + "/" + id + "/cancel").with(as(cb))).andExpect(status().isConflict());
        // the approved finalisation freezes the authorisations (US-PAY-079)
        UUID authA = ADMIN.queryForObject("""
                select id from pay.pit_finalisation_auth where tenant_id = ? and employment_id = ?""", UUID.class,
                tenant, ea);
        mvc.perform(post("/api/v1/payroll/pit/finalisation-authorisations/" + authA + "/withdraw").with(as(cb)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("finalisation-frozen"));

        // refunds / extra withholding are paid in a run or settled outside payroll
        UUID lineA = UUID.fromString((String) line(approved, ea).get("id"));
        UUID lineB = UUID.fromString((String) line(approved, eb).get("id"));
        postJson(cb, BASE + "/lines/" + lineA + "/adjustment", """
                {"status":"INCLUDED"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("adjustment-run-required"));
        postJson(cb, BASE + "/lines/" + lineA + "/adjustment", """
                {"status":"INCLUDED","runId":"%s"}""".formatted(marchRun))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.adjustmentStatus").value("INCLUDED"))
                .andExpect(jsonPath("$.adjustmentRunId").value(marchRun.toString()));
        postJson(cb, BASE + "/lines/" + lineB + "/adjustment", """
                {"status":"SETTLED","note":"NLĐ tự nộp bổ sung"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.adjustmentStatus").value("SETTLED"));
        postJson(cb, BASE + "/lines/" + lineB + "/adjustment", """
                {"status":"SETTLED","note":"lần hai"}""")
                .andExpect(status().isConflict());
        postJson(le2Only, BASE + "/lines/" + lineB + "/adjustment", """
                {"status":"SETTLED","note":"x"}""")
                .andExpect(status().isNotFound());

        mvc.perform(get(BASE).param("legalEntityId", le.toString()).param("taxYear", "2027").with(as(cb)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.status").value("APPROVED"));
    }
}
