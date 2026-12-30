package vn.yourhrm.recruitment.candidates;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * PPL-P2C-12 (R2-Dev4): the codes that travel through the hire hand-off are checked at entry against Core's master
 * data: a wrong gender / nationality is refused with 422 {@code unknown-code} naming the field.
 */
class HandoffCodesIT extends IntegrationTest {

    ResultActions create(TestUser u, String json) throws Exception {
        return mvc.perform(post("/api/v1/recruitment/candidates").with(as(u))
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void candidateCodesAreCheckedAgainstCoresCatalogue() throws Exception {
        UUID tenant = FIX.tenant("rec-r2-codes");
        UUID role = FIX.role(tenant, "REC_RECRUITER", false, RecruitmentPermissions.CANDIDATE_VIEW,
                RecruitmentPermissions.CANDIDATE_MANAGE);
        TestUser u = FIX.user(tenant, "rec-codes-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(u, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        vn.yourhrm.people.PersonTestData.vietNam(ADMIN);
        ADMIN.update("""
                insert into core.code_list (list_code, name_vi, name_en, is_tenant_extensible, owner_module)
                values ('GENDER', 'GENDER', 'GENDER', true, 'hr') on conflict do nothing""");
        ADMIN.update("""
                insert into core.code_value (tenant_id, list_code, value_code, label_vi, label_en)
                values (?, 'GENDER', 'F', 'Nữ', 'Female') on conflict do nothing""", tenant);

        create(u, "{\"fullName\":\"Lê Thị Mai\",\"genderCode\":\"FEMALE\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown-code"))
                .andExpect(jsonPath("$.field").value("genderCode"))
                .andExpect(jsonPath("$.list").value("GENDER"));
        create(u, "{\"fullName\":\"Lê Thị Mai\",\"genderCode\":\"F\",\"nationalityCode\":\"V1\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.field").value("nationalityCode"));
        create(u, "{\"fullName\":\"Lê Thị Mai\",\"genderCode\":\"F\",\"nationalityCode\":\"vn\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.candidate.nationalityCode").value("VN"));
    }
}
