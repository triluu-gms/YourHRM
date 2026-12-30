package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.ContractJobs;
import vn.yourhrm.people.internal.application.contract.ContractNotificationTemplates;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * P2C Dev8, decision PPL-P2C-07: the probation-result screen (draft with prefilled next contract, probation appraisal
 * state), late results, the daily overdue alert, no self-recording.
 */
class ProbationResultP2cIT extends ContractTestBase {

    static final String BASE = "/api/v1/people";

    @Autowired
    ContractJobs jobs;

    @Test
    void aPassedProbationAgreementDraftsThePrefilledLabourContract() throws Exception {
        World w = world("p2c07-draft");
        LocalDate today = LocalDate.now();
        LocalDate end = today.plusDays(30);
        UUID p = signedContract(w, w.emp().employmentId(), "{\"contractTypeCode\":\"PROBATION\",\"startDate\":\""
                + today.minusDays(20) + "\",\"endDate\":\"" + end + "\",\"probationLevelCode\":\"COLLEGE_OR_ABOVE\","
                + "\"signatoryName\":\"Lê Văn Giám\",\"signatoryTitle\":\"Giám đốc\"}");
        String draft = mvc.perform(get(BASE + "/contracts/" + p + "/probation-result/draft").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("DIRECT"))
                .andExpect(jsonPath("$.agreement").value(true))
                .andExpect(jsonPath("$.late").value(false))
                .andExpect(jsonPath("$.nextContractSource").value("TENANT_DEFAULT"))
                .andExpect(jsonPath("$.nextContract.contractTypeCode").value("DEFINITE"))
                .andExpect(jsonPath("$.nextContract.startDate").value(end.plusDays(1).toString()))
                .andExpect(jsonPath("$.nextContract.endDate").value(end.plusDays(1).plusMonths(12).minusDays(1)
                        .toString()))
                .andExpect(jsonPath("$.nextContract.signatoryName").value("Lê Văn Giám"))
                .andExpect(jsonPath("$.nextContract.probationDays").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String next = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                JsonPath.read(draft, "$.nextContract"));
        postJson(w.hr(), BASE + "/contracts/" + p + "/probation-result", "{\"result\":\"PASS\",\"resultDate\":\""
                + today + "\",\"signatoryName\":\"Lê Văn Giám\",\"nextContract\":" + next + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nextContract.status").value("DRAFT"))
                .andExpect(jsonPath("$.nextContract.contractTypeCode").value("DEFINITE"))
                .andExpect(jsonPath("$.nextContract.startDate").value(end.plusDays(1).toString()));
        mvc.perform(get(BASE + "/contracts/" + p + "/probation-result/draft").with(as(w.hr())))
                .andExpect(jsonPath("$.mode").value("RECORDED")).andExpect(jsonPath("$.lockedResult").value("PASS"));

        // the employee on probation cannot record their own result
        Employee other = PPL.employee(w.tenant(), w.le(), w.unit(), "Phạm", "Cường", HIRE);
        UUID c = signedContract(w, other.employmentId(), "{\"contractTypeCode\":\"DEFINITE\",\"startDate\":\""
                + today.minusDays(5) + "\",\"endDate\":\"" + today.plusMonths(12) + "\",\"probationDays\":30,"
                + "\"probationLevelCode\":\"INTERMEDIATE\"}");
        TestUser self = PPL.userWith(w.tenant(), "TENANT", List.of(), PeoplePermissions.CONTRACT_UPDATE,
                PeoplePermissions.CONTRACT_VIEW);
        FIX.assign(self, FIX.role(w.tenant(), "ESS_" + UUID.randomUUID().toString().substring(24), false,
                PeoplePermissions.ESS_VIEW), "SELF", List.of(), true, TestFixtures.EPOCH, null);
        PPL.link(self, other);
        mvc.perform(get(BASE + "/contracts/" + c + "/probation-result/draft").with(as(self)))
                .andExpect(jsonPath("$.ownProbation").value(true)).andExpect(jsonPath("$.agreement").value(false));
        postJson(self, BASE + "/contracts/" + c + "/probation-result", "{\"result\":\"PASS\"}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("own-probation"));
        // a passed probation clause: the contract continues, no next contract
        postJson(w.hr(), BASE + "/contracts/" + c + "/probation-result", "{\"result\":\"PASS\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.nextContract").doesNotExist());
    }

    @Test
    void anOpenProbationAppraisalBlocksTheDirectResult() throws Exception {
        World w = world("p2c07-appraisal");
        LocalDate today = LocalDate.now();
        UUID c = signedContract(w, w.emp().employmentId(), "{\"contractTypeCode\":\"DEFINITE\",\"startDate\":\""
                + today.minusDays(5) + "\",\"endDate\":\"" + today.plusMonths(12) + "\",\"probationDays\":30,"
                + "\"probationLevelCode\":\"INTERMEDIATE\"}");
        UUID tpl = id(postJson(w.hr(), BASE + "/appraisal-templates", """
                {"code":"TV","name":"Đánh giá thử việc","templateType":"PROBATION",
                 "competencies":[{"code":"SKILL","name":"Chuyên môn","weight":100}],
                 "ratingScale":[{"code":"DAT","name":"Đạt","minScore":3},{"code":"KDAT","name":"Không đạt","minScore":0}]}""")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        UUID apr = id(postJson(w.hr(), BASE + "/contracts/" + c + "/probation-appraisal",
                "{\"templateId\":\"" + tpl + "\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        mvc.perform(get(BASE + "/contracts/" + c + "/probation-result/draft").with(as(w.hr())))
                .andExpect(jsonPath("$.mode").value("BLOCKED"))
                .andExpect(jsonPath("$.appraisal.id").value(apr.toString()));
        postJson(w.hr(), BASE + "/contracts/" + c + "/probation-result", "{\"result\":\"FAIL\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("probation-appraisal-open"));
        // once finalised, the result is locked to the recommendation of the appraisal
        ADMIN.update("""
                update hr.appraisal set status = 'FINALISED', recommendation = 'PASS', manager_score = 4,
                       finalised_at = now() where id = ?""", apr);
        mvc.perform(get(BASE + "/contracts/" + c + "/probation-result/draft").with(as(w.hr())))
                .andExpect(jsonPath("$.mode").value("APPRAISAL")).andExpect(jsonPath("$.lockedResult").value("PASS"));
        postJson(w.hr(), BASE + "/contracts/" + c + "/probation-result", "{\"result\":\"FAIL\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("probation-appraisal-finalised"));
        int v = ADMIN.queryForObject("select version from hr.appraisal where id = ?", Integer.class, apr);
        postJson(w.hr(), BASE + "/appraisals/" + apr + "/probation-result", "{\"version\":" + v + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.contract.probationResult").value("PASS"));
    }

    @Test
    void afterTheProbationEndOnlyALatePassWithAReasonIsRecordedAndHrIsRemindedDaily() throws Exception {
        World w = world("p2c07-late");
        UUID p = signedContract(w, w.emp().employmentId(), "{\"contractTypeCode\":\"PROBATION\",\"startDate\":"
                + "\"2025-01-01\",\"endDate\":\"2025-03-01\",\"probationLevelCode\":\"COLLEGE_OR_ABOVE\"}");
        Employee other = PPL.employee(w.tenant(), w.le(), w.unit(), "Phạm", "Cường", HIRE);
        UUID c = signedContract(w, other.employmentId(), "{\"contractTypeCode\":\"DEFINITE\",\"startDate\":"
                + "\"2025-01-01\",\"endDate\":\"2027-12-31\",\"probationDays\":30,"
                + "\"probationLevelCode\":\"INTERMEDIATE\"}");

        // listed as overdue (negative days left) and reminded every day until recorded
        mvc.perform(get(BASE + "/contracts/probations-ending?includeOverdue=true").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].daysLeft").value(org.hamcrest.Matchers.lessThan(0)));
        mvc.perform(get(BASE + "/contracts/probations-ending").with(as(w.hr())))
                .andExpect(jsonPath("$.length()").value(0));
        LocalDate today = LocalDate.now();
        assertThat(as(w.hr(), () -> jobs.runDaily(today)).probationAlerts()).isEqualTo(2);
        assertThat(notifications(w.tenant(), ContractNotificationTemplates.PROBATION_RESULT_OVERDUE)).isPositive();
        assertThat(ADMIN.queryForObject("select status from hr.contract where id = ?", String.class, p))
                .isEqualTo("EXPIRED");
        mvc.perform(get(BASE + "/contracts/" + p + "/probation-result/draft").with(as(w.hr())))
                .andExpect(jsonPath("$.late").value(true));

        // a late FAIL is refused; a late PASS needs its reason
        postJson(w.hr(), BASE + "/contracts/" + c + "/probation-result", "{\"result\":\"FAIL\"}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("probation-result-late"));
        postJson(w.hr(), BASE + "/contracts/" + c + "/probation-result", "{\"result\":\"PASS\"}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("late-reason-required"));
        postJson(w.hr(), BASE + "/contracts/" + c + "/probation-result",
                "{\"result\":\"PASS\",\"lateReason\":\"Quên ghi nhận, nhân viên vẫn làm việc\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.contract.probationResult").value("PASS"));
        assertThat(ADMIN.queryForObject("select probation_result_late_reason from hr.contract where id = ?",
                String.class, c)).isEqualTo("Quên ghi nhận, nhân viên vẫn làm việc");
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where object_id = ? and action = 'PROBATION_RESULT_LATE'""",
                Integer.class, c)).isEqualTo(1);
        // the expired probation agreement passes late into a draft labour contract
        postJson(w.hr(), BASE + "/contracts/" + p + "/probation-result",
                "{\"result\":\"PASS\",\"lateReason\":\"Tiếp tục làm việc\",\"nextContract\":"
                        + "{\"contractTypeCode\":\"INDEFINITE\"}}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.nextContract.status").value("DRAFT"))
                .andExpect(jsonPath("$.nextContract.startDate").value("2025-03-02"));
        mvc.perform(get(BASE + "/contracts/probations-ending?includeOverdue=true").with(as(w.hr())))
                .andExpect(jsonPath("$.length()").value(0));
    }
}
