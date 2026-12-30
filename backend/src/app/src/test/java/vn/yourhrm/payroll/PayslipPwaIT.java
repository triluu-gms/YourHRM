package vn.yourhrm.payroll;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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
 * Payslips on the PWA (BR-SAAS-077, decision SAAS-P2C-12): every payslip answer is {@code Cache-Control: no-store}
 * (errors included); opening the payslips from the installed app ({@code X-Yhrm-Client: pwa}) needs a fresh step-up
 * under the default tenant setting {@code pay.payslip_view_step_up = PWA}; the web keeps its behaviour; {@code ALWAYS}
 * asks every client and {@code NEVER} nobody.
 */
class PayslipPwaIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final String ESS = "/api/v1/payroll/payslips/ess";
    static final String PWA = "X-Yhrm-Client";

    @Autowired
    ApplicationEventPublisher events;

    static RequestPostProcessor stepUp(TestUser u) {
        return PayslipWorld.ess(u, "step-up", Instant.now().minusSeconds(30));
    }

    static RequestPostProcessor plain(TestUser u) {
        return PayslipWorld.ess(u, null, null);
    }

    @Test
    void theInstalledAppOpensPayslipsOnlyAfterAStepUpAndNothingIsCached() throws Exception {
        UUID tenant = FIX.tenant("pay-slip-pwa");
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID person = PPL.person(tenant, "Trần", "Di Động", LocalDate.of(1992, 6, 1));
        UUID employment = Ids.newId();
        TestUser owner = FIX.owner(tenant);
        SimulationIT.in(owner, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, LocalDate.of(2026, 1, 1), false,
                    "NEW", "NV0777", "Trần Di Động", LocalDate.of(2026, 1, 1), null, null, "EMPLOYEE", null, null,
                    null, null, null, null, null, null, null, null, List.of()));
            return null;
        });
        TestUser me = PPL.userWith(tenant, "SELF", List.of(), PayrollPermissions.PAYSLIP_SELF);
        PPL.link(me, new PeopleFixtures.Employee(person, employment, null));
        String emp = employment.toString();
        UUID unknown = Ids.newId();

        // web (no client header): unchanged, but never cached
        mvc.perform(get(ESS).param("employmentId", emp).with(plain(me))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Pragma", "no-cache"));
        mvc.perform(get(ESS + "/preference").param("employmentId", emp).with(plain(me)))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));

        // the installed app without a (fresh) step-up: refused before anything is read, still no-store
        mvc.perform(get(ESS).param("employmentId", emp).header(PWA, "pwa").with(plain(me)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"))
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(ESS).param("employmentId", emp).header(PWA, "pwa")
                        .with(PayslipWorld.ess(me, "step-up", Instant.now().minusSeconds(3600))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));
        mvc.perform(get(ESS + "/" + unknown).header(PWA, "pwa").with(plain(me)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));
        mvc.perform(get(ESS + "/" + unknown + "/pdf").header(PWA, "pwa").with(plain(me)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));
        // the delivery preference is not the payslip: no step-up
        mvc.perform(get(ESS + "/preference").param("employmentId", emp).header(PWA, "pwa").with(plain(me)))
                .andExpect(status().isOk());

        // with a fresh step-up: open
        mvc.perform(get(ESS).param("employmentId", emp).header(PWA, "pwa").with(stepUp(me)))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isArray())
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(ESS + "/" + unknown).header(PWA, "pwa").with(stepUp(me))).andExpect(status().isNotFound())
                .andExpect(header().string("Cache-Control", "no-store"));

        // ALWAYS: the web asks too; NEVER: nobody asks
        setting(owner, "\"ALWAYS\"");
        mvc.perform(get(ESS).param("employmentId", emp).with(plain(me))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("step-up-required"));
        mvc.perform(get(ESS).param("employmentId", emp).with(stepUp(me))).andExpect(status().isOk());
        setting(owner, "\"NEVER\"");
        mvc.perform(get(ESS).param("employmentId", emp).header(PWA, "pwa").with(plain(me)))
                .andExpect(status().isOk());
        mvc.perform(put("/api/v1/core/settings/pay.payslip_view_step_up").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"level\":\"TENANT\",\"value\":\"SOMETIMES\"}"))
                .andExpect(status().is4xxClientError());
    }

    void setting(TestUser owner, String value) throws Exception {
        mvc.perform(put("/api/v1/core/settings/pay.payslip_view_step_up").with(as(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"level\":\"TENANT\",\"value\":" + value + "}"))
                .andExpect(status().isOk());
    }
}
