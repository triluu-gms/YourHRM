package vn.yourhrm.saas;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Onboarding wizard (BR-SAAS-074): steps DONE from the modules' own data (Core legal entities / org units / users,
 * People employments, Payroll pay calendars), marked done by hand or skipped (with a reason) by the admin, reopened;
 * % progress and the next step.
 */
class OnboardingIT extends IntegrationTest {

    private static final String BASE = "/api/v1/saas/onboarding";

    @Test
    void stepsFollowTheModulesDataAndTheAdminsChoices() throws Exception {
        UUID tenant = FIX.tenant("onb");
        TestUser owner = FIX.owner(tenant);
        UUID role = FIX.role(tenant, "R_ONB", false, SaasPermissions.GOLIVE_VIEW, SaasPermissions.GOLIVE_UPDATE);
        FIX.assign(owner, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser viewer = FIX.user(tenant, "viewer@onb.local");
        UUID viewRole = FIX.role(tenant, "R_ONB_VIEW", false, SaasPermissions.GOLIVE_VIEW);
        FIX.assign(viewer, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        // owner + viewer = 2 user accounts: USER_INVITES done; no legal entity yet
        mvc.perform(get(BASE).with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(8))
                .andExpect(jsonPath("$.steps[0].code").value("COMPANY"))
                .andExpect(jsonPath("$.steps[0].status").value("TODO"))
                .andExpect(jsonPath("$.steps[0].signalAvailable").value(true))
                .andExpect(jsonPath("$.steps[0].path").value("/core/legal-entities"))
                .andExpect(jsonPath("$.steps[6].code").value("USER_INVITES"))
                .andExpect(jsonPath("$.steps[6].status").value("DONE"))
                .andExpect(jsonPath("$.steps[6].count").value(2))
                .andExpect(jsonPath("$.steps[4].code").value("PAY_CALENDAR"))
                .andExpect(jsonPath("$.steps[4].signalAvailable").value(true))
                .andExpect(jsonPath("$.steps[2].code").value("WORK_SCHEDULE"))
                .andExpect(jsonPath("$.nextStep").value("COMPANY"));

        FIX.legalEntity(tenant, "LE1");
        mvc.perform(get(BASE).with(as(owner)))
                .andExpect(jsonPath("$.steps[0].status").value("DONE"))
                .andExpect(jsonPath("$.nextStep").value("ORG_STRUCTURE"));

        // skipping needs a reason; viewers cannot change anything
        mvc.perform(post(BASE + "/steps/WORK_SCHEDULE/skip").with(as(owner)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("onboarding-skip-reason-required"));
        mvc.perform(post(BASE + "/steps/WORK_SCHEDULE/skip").with(as(viewer)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/steps/WORK_SCHEDULE/skip").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"Office hours only, no shifts\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.steps[2].status").value("SKIPPED"))
                .andExpect(jsonPath("$.steps[2].note").value("Office hours only, no shifts"))
                .andExpect(jsonPath("$.steps[2].setBy").value(owner.userId().toString()));
        mvc.perform(post(BASE + "/steps/LEAVE_POLICY/done").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.steps[3].status").value("MANUAL_DONE"))
                // COMPANY, WORK_SCHEDULE, LEAVE_POLICY, USER_INVITES of 8
                .andExpect(jsonPath("$.done").value(4))
                .andExpect(jsonPath("$.percent").value(50));
        mvc.perform(delete(BASE + "/steps/LEAVE_POLICY").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.steps[3].status").value("TODO"))
                .andExpect(jsonPath("$.percent").value(37));
        mvc.perform(post(BASE + "/steps/NOPE/done").with(as(owner))).andExpect(status().isNotFound());
        mvc.perform(get(BASE).with(as(viewer))).andExpect(status().isOk());
    }
}
