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
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Prior-employer income for the PIT finalisation (BR-PAY-063, Payroll P2 Dev3): an employee transferred within the
 * group from LE2 to LE1 authorises LE1; the income at LE2 is pulled from its payroll and an external group company's
 * income is entered; the finalisation of LE1 then counts both.
 */
class PriorIncomeIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll/pit/prior-income";

    @Autowired
    ApplicationEventPublisher events;

    void opening(UUID tenant, UUID le, UUID employment, String month, String code, String amount) {
        ADMIN.update("""
                insert into pay.ytd_balance (tenant_id, employment_id, legal_entity_id, tax_year, balance_month,
                       balance_code, amount, source, import_job_id)
                values (?, ?, ?, 2027, cast(? as date), ?, ?, 'OPENING', ?)""", tenant, employment, le, month, code,
                new BigDecimal(amount), Ids.newId());
    }

    @Test
    void groupAndExternalIncomeAreCountedByTheFinalisation() throws Exception {
        UUID tenant = FIX.tenant("pay-prior-income");
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        ADMIN.update("update core.legal_entity_version set tax_authority_code = '10101' where legal_entity_id = ?",
                le);
        PitLedgerIT.pitLaw(tenant);
        UUID role = FIX.role(tenant, "PAY_PRIOR", false, PayrollPermissions.PIT_DECLARATION,
                PayrollPermissions.PIT_VIEW, PayrollPermissions.PIT_PRIOR_INCOME);
        TestUser cb = FIX.user(tenant, "prior-" + suffix + "@test.local");
        FIX.assign(cb, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser le1Only = FIX.user(tenant, "prior1-" + suffix + "@test.local");
        FIX.assign(le1Only, role, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);

        UUID person = Ids.newId();
        UUID old = Ids.newId();
        UUID now = Ids.newId();
        LocalDate jan = LocalDate.of(2027, 1, 1);
        LocalDate jul = LocalDate.of(2027, 7, 1);
        SimulationIT.in(cb, () -> {
            events.publishEvent(new EmployeeHired(tenant, le2, person, old, jan, false, "NEW", "P2-" + suffix,
                    "NV chuyển", jan, null, null, "EMPLOYEE", null, null, null, null, null, null, null, null, null,
                    null, List.of()));
            events.publishEvent(new EmployeeHired(tenant, le, person, now, jul, false, "TRANSFER", "P1-" + suffix,
                    "NV chuyển", jul, null, null, "EMPLOYEE", null, null, null, null, null, null, null, null, null,
                    null, List.of()));
            return null;
        });
        opening(tenant, le2, old, "2027-03-01", "TAXABLE", "30000000");
        opening(tenant, le2, old, "2027-03-01", "SI_EE", "2000000");
        opening(tenant, le2, old, "2027-03-01", "PIT_WITHHELD", "1000000");
        opening(tenant, le, now, "2027-08-01", "TAXABLE", "40000000");
        opening(tenant, le, now, "2027-08-01", "PIT_WITHHELD", "2000000");
        ADMIN.update("""
                insert into pay.pit_finalisation_auth (tenant_id, employment_id, person_id, legal_entity_id, tax_year,
                       is_eligible, as_of_date, status, signed_at, signed_via)
                values (?, ?, ?, ?, 2027, true, '2028-01-15', 'AUTHORISED', now(), 'ESS')""", tenant, now, person, le);

        String before = mvc.perform(post("/api/v1/payroll/pit/finalisations/calculate")
                        .param("legalEntityId", le.toString()).param("taxYear", "2027").with(as(cb)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(((Number) PitFinalisationIT.line(before, now).get("taxable")).longValue()).isEqualTo(40_000_000L);

        // a user of LE1 only cannot read LE2's payroll
        mvc.perform(post(BASE + "/pull").with(as(le1Only)).contentType(MediaType.APPLICATION_JSON).content("""
                        {"employmentId":"%s","taxYear":2027,"sourceLegalEntityId":"%s"}""".formatted(now, le2)))
                .andExpect(status().isNotFound());
        mvc.perform(post(BASE + "/pull").with(as(cb)).contentType(MediaType.APPLICATION_JSON).content("""
                        {"employmentId":"%s","taxYear":2027,"sourceLegalEntityId":"%s"}""".formatted(now, le2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceKind").value("GROUP_ENTITY"))
                .andExpect(jsonPath("$.taxable").value(30000000))
                .andExpect(jsonPath("$.insurance").value(2000000))
                .andExpect(jsonPath("$.pitWithheld").value(1000000))
                .andExpect(jsonPath("$.fromMonth").value("2027-03-01"));
        mvc.perform(post(BASE + "/pull").with(as(cb)).contentType(MediaType.APPLICATION_JSON).content("""
                        {"employmentId":"%s","taxYear":2027,"sourceLegalEntityId":"%s"}""".formatted(now, le2)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("prior-income-exists"));
        String ext = mvc.perform(post(BASE).with(as(cb)).contentType(MediaType.APPLICATION_JSON).content("""
                        {"employmentId":"%s","taxYear":2027,"sourceEmployerName":"Công ty CP Thành viên",
                         "sourceEmployerMst":"0101234567","fromMonth":"2027-01-01","toMonth":"2027-02-01",
                         "taxable":10000000,"pitWithheld":500000,"certificateRef":"CT/27E 0000012"}"""
                        .formatted(now)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sourceKind").value("EXTERNAL"))
                .andReturn().getResponse().getContentAsString();

        String after = mvc.perform(post("/api/v1/payroll/pit/finalisations/calculate")
                        .param("legalEntityId", le.toString()).param("taxYear", "2027").with(as(cb)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Map<String, Object> l = PitFinalisationIT.line(after, now);
        assertThat(((Number) l.get("taxable")).longValue()).isEqualTo(80_000_000L);
        assertThat(((Number) l.get("siDeduction")).longValue()).isEqualTo(2_000_000L);
        assertThat(((Number) l.get("pitWithheld")).longValue()).isEqualTo(3_500_000L);
        assertThat(((Number) l.get("refund")).longValue()).isEqualTo(3_500_000L);
        @SuppressWarnings("unchecked")
        List<String> notes = (List<String>) l.get("notes");
        assertThat(notes).anyMatch(n -> n.startsWith("prior-employer-income"));

        // cancelling the external record takes it out again
        UUID extId = UUID.fromString(JsonPath.read(ext, "$.id"));
        mvc.perform(post(BASE + "/" + extId + "/cancel").with(as(cb)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Sai chứng từ\",\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        String again = mvc.perform(post("/api/v1/payroll/pit/finalisations/calculate")
                        .param("legalEntityId", le.toString()).param("taxYear", "2027").with(as(cb)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(((Number) PitFinalisationIT.line(again, now).get("taxable")).longValue()).isEqualTo(70_000_000L);
        mvc.perform(get(BASE).param("legalEntityId", le.toString()).param("taxYear", "2027").with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
    }
}
