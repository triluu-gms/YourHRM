package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/** Recruitment cost (BR-REC-058) and the hiring reports R-05, R-06, R-11 (min group 5), R-12, R-13, P14, P16. */
class CostReportIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    static final String PERIOD = "?from=2020-01-01&to=2100-01-01";
    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);

    @Test
    void costsAndReports() throws Exception {
        HiringFixtures.World w = rec.world("rec-cost", RecruitmentPermissions.COST_VIEW,
                RecruitmentPermissions.COST_UPDATE, RecruitmentPermissions.HIRING_REPORT_VIEW,
                RecruitmentPermissions.PRIVACY_VIEW);
        UUID[] ro = rec.requisition(w, 3);

        post(w.hr(), "/costs", """
                {"category":"REFERRAL_BONUS","amount":1,"incurredOn":"2026-12-01","sourceChannel":"REFERRAL"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-cost-category"));
        post(w.hr(), "/costs", """
                {"category":"JOB_BOARD","amount":6000000,"incurredOn":"2026-12-01","jobOpeningId":"%s",
                 "sourceChannel":"TOPCV","vendorName":"TopCV"}""".formatted(ro[1]))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requisitionId").value(ro[0].toString()))
                .andExpect(jsonPath("$.orgUnitId").value(w.unit().id().toString()));
        String agency = body(post(w.hr(), "/costs", """
                {"category":"AGENCY","amount":9000000,"incurredOn":"2026-12-02","sourceChannel":"AGENCY"}""")
                .andExpect(status().isOk()));
        String agencyId = JsonPath.read(agency, "$.id");
        post(w.hr(), "/costs/" + agencyId + "/void", "{\"reason\":\"Nhập trùng\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VOIDED"));
        post(w.hr(), "/costs/" + agencyId + "/void", "{\"reason\":\"x\"}").andExpect(status().isConflict());
        mvc.perform(get(BASE + "/costs").with(as(w.hr()))).andExpect(jsonPath("$.length()").value(2));

        // 6 women and 2 men apply through TopCV; one woman is hired
        UUID hired = null;
        for (int i = 0; i < 8; i++) {
            UUID c = rec.candidate(w, "Ứng viên " + i);
            ADMIN.update("update rec.candidate set gender_code = ? where tenant_id = ? and id = ?",
                    i < 6 ? "F" : "M", w.tenant(), c);
            UUID app = UUID.randomUUID();
            ADMIN.update("""
                    insert into rec.application (tenant_id, id, candidate_id, job_opening_id, source_channel)
                    values (?, ?, ?, ?, 'TOPCV')""", w.tenant(), app, c, ro[1]);
            if (i == 0) {
                hired = app;
            }
        }
        ADMIN.update("update rec.application set status = 'HIRED', hired_at = now() where tenant_id = ? and id = ?",
                w.tenant(), hired);

        mvc.perform(get(BASE + "/reports/source-effectiveness" + PERIOD).with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[?(@.source == 'TOPCV')].applications").value(8))
                .andExpect(jsonPath("$.rows[?(@.source == 'TOPCV')].hires").value(1))
                .andExpect(jsonPath("$.rows[?(@.source == 'TOPCV')].cost_per_hire").value(6000000))
                .andExpect(jsonPath("$.totals.hires").value(1));
        mvc.perform(get(BASE + "/reports/cost" + PERIOD).with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.cost").value(6000000))
                .andExpect(jsonPath("$.totals.cost_per_hire").value(6000000));

        String diversity = body(mvc.perform(get(BASE + "/reports/diversity" + PERIOD).with(as(w.hr())))
                .andExpect(status().isOk()));
        List<Integer> women = JsonPath.read(diversity,
                "$.rows[?(@.stage == 'APPLIED' && @.dimension == 'GENDER' && @.value == 'F')].count");
        assertThat(women).containsExactly(6);
        List<Boolean> men = JsonPath.read(diversity,
                "$.rows[?(@.stage == 'APPLIED' && @.dimension == 'GENDER' && @.value == 'M')].suppressed");
        assertThat(men).containsExactly(true);
        assertThat(diversity).doesNotContain("\"count\":2");
        List<Object> hiredCount = JsonPath.read(diversity, "$.rows[?(@.stage == 'HIRED')].count");
        assertThat(hiredCount).allMatch(java.util.Objects::isNull);

        mvc.perform(get(BASE + "/reports/privacy" + PERIOD).with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.legal_holds_active").value(0));
        mvc.perform(get(BASE + "/reports/quality-of-hire" + PERIOD).with(as(w.hr()))).andExpect(status().isOk());
        mvc.perform(get(BASE + "/reports/referrals" + PERIOD).with(as(w.hr()))).andExpect(status().isOk());
        mvc.perform(get(BASE + "/statistics/hires" + PERIOD).with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].genderCode").value("F")).andExpect(jsonPath("$[0].hires").value(1));
        mvc.perform(get(BASE + "/statistics/usage").with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeOpenings").value(1)).andExpect(jsonPath("$.candidatesStored").value(8));

        // another tenant sees none of it
        HiringFixtures.World other = rec.world("rec-cost2", RecruitmentPermissions.COST_VIEW,
                RecruitmentPermissions.HIRING_REPORT_VIEW);
        mvc.perform(get(BASE + "/costs").with(as(other.hr()))).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(BASE + "/reports/source-effectiveness" + PERIOD).with(as(other.hr())))
                .andExpect(jsonPath("$.rows.length()").value(0));
    }

    ResultActions post(TestUser u, String path, String json) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(BASE + path)
                .with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }
}
