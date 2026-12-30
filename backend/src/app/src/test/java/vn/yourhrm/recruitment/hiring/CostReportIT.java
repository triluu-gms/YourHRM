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

    /** D-rec-int-07: R-13 by recruiter (opening team, requisition team as fallback, several, none). */
    @Test
    void qualityOfHireByRecruiter() throws Exception {
        HiringFixtures.World w = rec.world("rec-r13", RecruitmentPermissions.HIRING_REPORT_VIEW);
        TestUser a = FIX.user(w.tenant(), "rec-a-" + w.tenant().toString().substring(24) + "@test.local");
        TestUser b = FIX.user(w.tenant(), "rec-b-" + w.tenant().toString().substring(24) + "@test.local");
        ADMIN.update("update core.user_account set display_name = 'Trần Thu Hà' where tenant_id = ? and id = ?",
                w.tenant(), a.userId());
        String ra = "{\"user_account_id\":\"" + a.userId() + "\",\"role\":\"RECRUITER\"}";
        String rb = "{\"user_account_id\":\"" + b.userId() + "\",\"role\":\"RECRUITER\"}";
        String hm = "{\"user_account_id\":\"" + w.hr().userId() + "\",\"role\":\"HIRING_MANAGER\"}";
        hire(w, "[" + ra + "," + hm + "]", "[]", "PASS");          // A on the opening
        hire(w, "[" + hm + "]", "[" + rb + "]", "FAIL");            // no recruiter on the opening: requisition's B
        hire(w, "[" + ra + "," + rb + "]", "[" + rb + "]", "PASS"); // both: counts for each
        hire(w, "[]", "[]", null);                                   // nobody

        mvc.perform(get(BASE + "/reports/quality-of-hire" + PERIOD + "&dimension=recruiter").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.dimension").value("recruiter"))
                .andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.rows[?(@.recruiter_id == '%s')].hires", a.userId()).value(2))
                .andExpect(jsonPath("$.rows[?(@.recruiter_id == '%s')].recruiter_name", a.userId())
                        .value("Trần Thu Hà"))
                .andExpect(jsonPath("$.rows[?(@.recruiter_id == '%s')].probation_pass_pct", a.userId()).value(100.0))
                .andExpect(jsonPath("$.rows[?(@.recruiter_id == '%s')].hires", b.userId()).value(2))
                .andExpect(jsonPath("$.rows[?(@.recruiter_id == '%s')].recruiter_name", b.userId()).value(b.login()))
                .andExpect(jsonPath("$.rows[?(@.recruiter_id == '%s')].probation_pass_pct", b.userId()).value(50.0))
                .andExpect(jsonPath("$.rows[2].recruiter_id").doesNotExist())
                .andExpect(jsonPath("$.rows[2].hires").value(1))
                .andExpect(jsonPath("$.notes[0]").value(org.hamcrest.Matchers.containsString("several recruiters")));
        // the source view is unchanged and stays the default
        mvc.perform(get(BASE + "/reports/quality-of-hire" + PERIOD).with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.dimension").value("source"))
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].source").value("CAREER_SITE"))
                .andExpect(jsonPath("$.rows[0].hires").value(4))
                .andExpect(jsonPath("$.rows[0].recruiter_id").doesNotExist())
                .andExpect(jsonPath("$.notes.length()").value(0));
        mvc.perform(get(BASE + "/reports/quality-of-hire" + PERIOD + "&dimension=manager").with(as(w.hr())))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-dimension"));
    }

    /** A hire accepted by People, with the given opening / requisition hiring teams and probation result. */
    void hire(HiringFixtures.World w, String openingTeam, String requisitionTeam, String probation) {
        HiringFixtures.Hiring h = rec.accepted(w, "Người được tuyển");
        UUID t = w.tenant();
        ADMIN.update("update rec.job_opening set hiring_team = cast(? as jsonb) where tenant_id = ? and id = ?",
                openingTeam, t, h.opening());
        ADMIN.update("update rec.requisition set hiring_team = cast(? as jsonb) where tenant_id = ? and id = ?",
                requisitionTeam, t, h.requisition());
        ADMIN.update("""
                update rec.application set status = 'HIRED', hired_at = now() where tenant_id = ? and id = ?""",
                t, h.application());
        ADMIN.update("""
                insert into rec.hire_handoff (tenant_id, candidate_id, application_id, offer_id, offer_version,
                       requisition_id, people_status, person_id, employment_id, started_on, probation_result)
                values (?, ?, ?, ?, 1, ?, 'ACCEPTED', ?, ?, current_date - 30, ?)""",
                t, h.candidate(), h.application(), h.offer(), h.requisition(), UUID.randomUUID(), UUID.randomUUID(),
                probation);
    }

    ResultActions post(TestUser u, String path, String json) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(BASE + path)
                .with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }
}
