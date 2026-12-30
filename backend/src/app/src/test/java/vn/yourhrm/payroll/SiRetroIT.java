package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Retroactive SI adjustments (BR-PAY-048, Payroll P2 Dev3): a past month restated in the SI history is detected with
 * its contribution deltas and late-payment interest; a late increase restates the month when confirmed; both are
 * listed on the D02-LT of the declaration month (change RETRO / INCREASE) and become DECLARED with its export.
 */
class SiRetroIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    ApplicationEventPublisher events;

    TestUser admin;
    UUID tenant;
    UUID le;

    UUID opening(Employee e, LocalDate month, String type, String eeRate, String erRate) {
        UUID id = Ids.newId();
        BigDecimal basis = new BigDecimal("10000000");
        ADMIN.update("""
                insert into pay.si_contribution (tenant_id, id, employment_id, person_id, legal_entity_id,
                       si_unit_code, contribution_month, insurance_type, source, status, basis_amount, ee_rate,
                       er_rate, ee_amount, er_amount, import_job_id)
                values (?, ?, ?, ?, ?, 'TS0001A', ?, ?, 'OPENING', 'CONTRIBUTE', ?, ?, ?, ?, ?, ?)""",
                tenant, id, e.employmentId(), e.personId(), le, month, type, basis, new BigDecimal(eeRate),
                new BigDecimal(erRate), basis.multiply(new BigDecimal(eeRate)), basis.multiply(new BigDecimal(erRate)),
                Ids.newId());
        return id;
    }

    @Test
    void detectInterestLateIncreaseAndD02() throws Exception {
        tenant = FIX.tenant("pay-si-retro");
        String suffix = tenant.toString().substring(24);
        le = FIX.legalEntity(tenant, "LE1");
        ADMIN.update("update core.legal_entity_version set si_unit_code = 'TS0001A' where legal_entity_id = ?", le);
        SimulationIT.law(tenant);
        TestLegalParameters.define(tenant, "VSS.FORM_VERSION", Map.of("D02_LT", "595-2017", "TK1_TS", "595-2017"));
        TestLegalParameters.define(tenant, "SI.LATE_PAYMENT.DAILY_RATE", new BigDecimal("0.0003"));
        UUID role = FIX.role(tenant, "PAY_SI_RETRO", false, PayrollPermissions.SI_RETRO, PayrollPermissions.SI_UPDATE,
                PayrollPermissions.SI_VIEW, PayrollPermissions.SI_DECLARATION);
        admin = FIX.user(tenant, "siretro-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        PPL.numberSeries(tenant);
        OrgUnit unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        LocalDate hire = LocalDate.of(2026, 1, 1);
        Employee a = PPL.employee(tenant, le, unit, "Lê", "An", hire);
        SimulationIT.in(admin, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, a.personId(), a.employmentId(), hire, false, "NEW",
                    "A-" + suffix, "Nhân viên A", hire, null, null, "EMPLOYEE", null, null, null, null, null, null,
                    null, null, null, null, List.of()));
            events.publishEvent(new SalaryChanged(tenant, le, a.personId(), a.employmentId(), hire, "HIRE",
                    Ids.newId(), null, "GROSS", "MONTHLY", new BigDecimal("10000000"), null, List.of(), null, "VND",
                    null, null, null, List.of(), "HIRE", null, hire, null, null, null, null, null, false, null,
                    false));
            return null;
        });
        LocalDate oct = LocalDate.of(2026, 10, 1);
        LocalDate nov = LocalDate.of(2026, 11, 1);
        UUID octSi = opening(a, oct, "SI", "0.08", "0.17");
        opening(a, oct, "HI", "0.015", "0.03");
        opening(a, nov, "SI", "0.08", "0.17");

        // October's SI salary corrected afterwards in the SI history: 10,000,000 -> 12,000,000
        mvc.perform(post("/api/v1/payroll/si-contributions/" + octSi + "/adjustments").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"basisAmount":12000000,"version":0}"""))
                .andExpect(status().isOk());

        // detected for the D02-LT of January 2027: deltas 160,000 / 340,000, due 30/11/2026, 51 days to 20/01/2027
        String det = mvc.perform(post("/api/v1/payroll/si-retro-adjustments/detect").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"legalEntityId":"%s","declarationMonth":"2027-01-01","asOf":"2027-01-20"}"""
                                .formatted(le)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.detected").value(1))
                .andExpect(jsonPath("$.adjustments[0].cause").value("RETRO_RECALC"))
                .andExpect(jsonPath("$.adjustments[0].insuranceType").value("SI"))
                .andExpect(jsonPath("$.adjustments[0].eeDelta").value(160000))
                .andExpect(jsonPath("$.adjustments[0].erDelta").value(340000))
                .andExpect(jsonPath("$.adjustments[0].dueDate").value("2026-11-30"))
                .andExpect(jsonPath("$.adjustments[0].lateDays").value(51))
                .andExpect(jsonPath("$.adjustments[0].interestAmount").value(7650))
                .andReturn().getResponse().getContentAsString();
        UUID detected = UUID.fromString(JsonPath.read(det, "$.adjustments[0].id"));
        // a second detection finds nothing new
        mvc.perform(post("/api/v1/payroll/si-retro-adjustments/detect").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"legalEntityId":"%s","declarationMonth":"2027-01-01"}""".formatted(le)))
                .andExpect(jsonPath("$.detected").value(0));
        mvc.perform(post("/api/v1/payroll/si-retro-adjustments/" + detected + "/confirm").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CONFIRMED"));

        // a late increase of November (SI only), restating the month when confirmed
        String late = mvc.perform(post("/api/v1/payroll/si-retro-adjustments").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"employmentId":"%s","originMonth":"2026-11-01","insuranceTypes":["SI"],
                                 "newBasis":12000000,"cause":"LATE_INCREASE","declarationMonth":"2027-01-01",
                                 "asOf":"2027-01-20"}""".formatted(a.employmentId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("DETECTED"))
                .andExpect(jsonPath("$[0].eeDelta").value(160000))
                .andExpect(jsonPath("$[0].lateDays").value(20))
                .andReturn().getResponse().getContentAsString();
        UUID lateId = UUID.fromString(JsonPath.read(late, "$[0].id"));
        mvc.perform(post("/api/v1/payroll/si-retro-adjustments/" + lateId + "/confirm").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CONFIRMED"));
        assertThat(ADMIN.queryForObject("""
                select basis_amount from pay.si_contribution where employment_id = ? and contribution_month = ?
                   and insurance_type = 'SI' and superseded_at is null""", BigDecimal.class, a.employmentId(), nov))
                .isEqualByComparingTo("12000000");
        // the restated month is not detected again
        mvc.perform(post("/api/v1/payroll/si-retro-adjustments/detect").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"legalEntityId":"%s","declarationMonth":"2027-01-01"}""".formatted(le)))
                .andExpect(jsonPath("$.detected").value(0));

        // D02-LT of January 2027 lists both: RETRO (DC) for October, INCREASE (TM) for November
        String gen = mvc.perform(post("/api/v1/payroll/si-declarations/generate").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"legalEntityId":"%s","month":"2027-01-01","formCode":"D02_LT"}""".formatted(le)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[?(@.changeType=='RETRO')].planCode").value("DC"))
                .andExpect(jsonPath("$.lines[?(@.changeType=='RETRO')].fromMonth").value("2026-10-01"))
                .andExpect(jsonPath("$.lines[?(@.reasonCode=='LATE_INCREASE')].planCode").value("TM"))
                .andReturn().getResponse().getContentAsString();
        UUID decl = UUID.fromString(JsonPath.read(gen, "$.id"));
        mvc.perform(get("/api/v1/payroll/si-declarations/" + decl + "/file").with(as(admin)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/payroll/si-retro-adjustments").param("legalEntityId", le.toString())
                        .param("declarationMonth", "2027-01-01").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.status=='DECLARED')]").isArray())
                .andExpect(jsonPath("$[0].status").value("DECLARED"))
                .andExpect(jsonPath("$[1].status").value("DECLARED"));
        mvc.perform(get("/api/v1/payroll/si-retro-adjustments/summary").param("legalEntityId", le.toString())
                        .param("declarationMonth", "2027-01-01").with(as(admin)))
                .andExpect(jsonPath("$.adjustments").value(2))
                .andExpect(jsonPath("$.interest").value(7650 + 3000));

        // without pay.si_retro.manage
        UUID viewer = FIX.role(tenant, "PAY_SI_VIEW", false, PayrollPermissions.SI_VIEW);
        TestUser v = FIX.user(tenant, "siview-" + suffix + "@test.local");
        FIX.assign(v, viewer, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        mvc.perform(get("/api/v1/payroll/si-retro-adjustments").param("legalEntityId", le.toString()).with(as(v)))
                .andExpect(status().isForbidden());
    }
}
