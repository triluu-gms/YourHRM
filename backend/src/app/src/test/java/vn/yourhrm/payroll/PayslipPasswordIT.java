package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * The payslip password on ESS (US-PAY-095, BR-PAY-102): set and reset by the employee only, with step-up; refused when
 * shorter than 8 characters or derived from the birth date or employee number; stored encrypted, never returned;
 * every change audited without the value; nobody else (HR included) can read or change it.
 */
class PayslipPasswordIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final String ESS = "/api/v1/payroll/payslips/ess";
    static final String SECRET = "Sóng-biển#2027";

    @Autowired
    ApplicationEventPublisher events;

    static RequestPostProcessor stepUp(TestUser u) {
        return PayslipWorld.ess(u, "step-up", Instant.now().minusSeconds(30));
    }

    static String body(UUID employment, String password) {
        return "{\"employmentId\":\"" + employment + "\",\"password\":\"" + password + "\"}";
    }

    @Test
    void theEmployeeSetsAndResetsTheirPasswordWithStepUpOnly() throws Exception {
        UUID tenant = FIX.tenant("pay-slip-password");
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID person = PPL.person(tenant, "Lê", "Lương", LocalDate.of(1990, 3, 15));
        UUID employment = Ids.newId();
        TestUser actor = FIX.owner(tenant);
        SimulationIT.in(actor, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, LocalDate.of(2026, 1, 1), false,
                    "NEW", "NV0042", "Lê Lương", LocalDate.of(2026, 1, 1), null, null, "EMPLOYEE", null, null, null,
                    null, null, null, null, null, null, null, List.of()));
            return null;
        });
        TestUser me = PPL.userWith(tenant, "SELF", List.of(), PayrollPermissions.PAYSLIP_SELF,
                PayrollPermissions.PAYSLIP_VIEW);
        PPL.link(me, new PeopleFixtures.Employee(person, employment, null));
        TestUser colleague = PPL.userWith(tenant, "SELF", List.of(), PayrollPermissions.PAYSLIP_SELF);
        List<String> hrPerms = new java.util.ArrayList<>(FIX.allCorePermissions());
        hrPerms.add(PayrollPermissions.PAYSLIP_VIEW);
        hrPerms.add(PayrollPermissions.PAYSLIP_SEND);
        TestUser hr = PPL.userWith(tenant, "TENANT", List.of(), hrPerms.toArray(String[]::new));

        mvc.perform(get(ESS + "/preference").param("employmentId", employment.toString()).with(stepUp(me)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.passwordSet").value(false))
                .andExpect(jsonPath("$.channel").value("EMAIL_PDF"));

        // no step-up, or a stale one: refused
        mvc.perform(put(ESS + "/password").with(PayslipWorld.ess(me, null, null))
                        .contentType(MediaType.APPLICATION_JSON).content(body(employment, SECRET)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));
        mvc.perform(put(ESS + "/password").with(PayslipWorld.ess(me, "step-up", Instant.now().minusSeconds(3600)))
                        .contentType(MediaType.APPLICATION_JSON).content(body(employment, SECRET)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));

        // the rules: length, birth date, employee number (the response names the rules, never the values)
        for (String[] c : List.of(new String[] {"Ab#1234", "TOO_SHORT"}, new String[] {"x15031990x", "BIRTH_DATE"},
                new String[] {"my-nv0042-pw", "EMPLOYEE_NO"})) {
            String res = mvc.perform(put(ESS + "/password").with(stepUp(me)).contentType(MediaType.APPLICATION_JSON)
                            .content(body(employment, c[0])))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.code").value("payslip-password-rejected"))
                    .andExpect(jsonPath("$.violations[0]").value(c[1])).andReturn().getResponse()
                    .getContentAsString();
            assertThat(res).doesNotContain(c[0]).doesNotContain("15031990").doesNotContain("NV0042");
        }

        // set: encrypted at rest, never returned
        String set = mvc.perform(put(ESS + "/password").with(stepUp(me)).contentType(MediaType.APPLICATION_JSON)
                        .content(body(employment, SECRET)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.passwordSet").value(true))
                .andExpect(jsonPath("$.passwordSetAt").isNotEmpty()).andReturn().getResponse().getContentAsString();
        assertThat(set).doesNotContain(SECRET);
        byte[] enc = ADMIN.queryForObject("""
                select pdf_password_enc from pay.payslip_delivery_preference where tenant_id = ? and person_id = ?""",
                byte[].class, tenant, person);
        assertThat(new String(enc, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("2027");
        assertThat(ADMIN.queryForObject("""
                select step_up_ref from pay.payslip_delivery_preference where tenant_id = ? and person_id = ?""",
                String.class, tenant, person)).startsWith("acr=step-up;auth_time=");
        // audited, without the value (business action and the redacted row change)
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'PAYSLIP_PASSWORD_SET'""",
                Integer.class, tenant)).isOne();
        assertThat(ADMIN.queryForList("""
                select coalesce(change::text, '') from audit.audit_event
                 where tenant_id = ? and object_type = 'payslip_delivery_preference'""", String.class, tenant))
                .isNotEmpty().noneMatch(s -> s.contains(SECRET) || s.contains("2027"));

        // nobody else: a colleague's SELF and HR do not find it
        mvc.perform(get(ESS + "/preference").param("employmentId", employment.toString()).with(stepUp(colleague)))
                .andExpect(status().isNotFound());
        mvc.perform(put(ESS + "/password").with(stepUp(colleague)).contentType(MediaType.APPLICATION_JSON)
                        .content(body(employment, "Another#Pass1"))).andExpect(status().isNotFound());
        mvc.perform(get(ESS + "/preference").param("employmentId", employment.toString()).with(stepUp(hr)))
                .andExpect(status().isForbidden());
        mvc.perform(delete(ESS + "/password").param("employmentId", employment.toString()).with(stepUp(hr)))
                .andExpect(status().isForbidden());

        // change, then reset
        mvc.perform(put(ESS + "/password").with(stepUp(me)).contentType(MediaType.APPLICATION_JSON)
                .content(body(employment, "Another#Pass1"))).andExpect(status().isOk());
        mvc.perform(delete(ESS + "/password").param("employmentId", employment.toString())
                        .with(PayslipWorld.ess(me, null, null)))
                .andExpect(status().isForbidden());
        mvc.perform(delete(ESS + "/password").param("employmentId", employment.toString()).with(stepUp(me)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.passwordSet").value(false));
        assertThat(ADMIN.queryForObject("""
                select status || ':' || (pdf_password_enc is null) from pay.payslip_delivery_preference
                 where tenant_id = ? and person_id = ?""", String.class, tenant, person))
                .isEqualTo("PASSWORD_CLEARED:true");
        assertThat(ADMIN.queryForList("""
                select action from audit.audit_event where tenant_id = ? and action like 'PAYSLIP_PASSWORD_%'
                 order by occurred_at""", String.class, tenant))
                .containsExactly("PAYSLIP_PASSWORD_SET", "PAYSLIP_PASSWORD_CHANGE", "PAYSLIP_PASSWORD_RESET");

        // the delivery channel
        mvc.perform(put(ESS + "/preference").with(PayslipWorld.ess(me, null, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employmentId\":\"" + employment + "\",\"channel\":\"ESS_ONLY\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.channel").value("ESS_ONLY"));
    }
}
