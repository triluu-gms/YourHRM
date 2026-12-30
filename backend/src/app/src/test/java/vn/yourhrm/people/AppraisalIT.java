package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Performance appraisal (BR-PPL-090..094, process P6): template and KPI library, cycle launch over the population,
 * cascaded goals approved by the line manager ({@code hr.APPRAISAL_GOALS}), OKR check-ins, self / manager reviews,
 * calibration against the guide, finalisation with {@code people.AppraisalFinalised} and the locked result; the
 * probation appraisal turned into the probation result of BR-PPL-052.
 */
class AppraisalIT extends ContractTestBase {

    static final String BASE = "/api/v1/people";

    record Team(World w, Employee manager, Employee emp, TestUser managerUser, TestUser employeeUser) {
    }

    Team team(String slug) {
        World w = world(slug);
        Employee manager = w.emp();
        Employee emp = PPL.employee(w.tenant(), w.le(), w.unit(), manager, "Trần", "Bình", HIRE);
        TestUser managerUser = PPL.userWith(w.tenant(), "DIRECT_REPORTS", List.of(),
                PeoplePermissions.APPRAISAL_REVIEW, PeoplePermissions.APPRAISAL_VIEW);
        PPL.link(managerUser, manager);
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?",
                managerUser.userId(), w.unit().id());
        TestUser employeeUser = PPL.userWith(w.tenant(), "SELF", List.of(), PeoplePermissions.ESS_VIEW,
                PeoplePermissions.ESS_REQUEST);
        PPL.link(employeeUser, emp);
        return new Team(w, manager, emp, managerUser, employeeUser);
    }

    ResultActions putJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(put(path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    void decide(TestUser approver, UUID subjectId, String action) throws Exception {
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subjectId);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"" + action + "\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
    }

    int version(UUID appraisal) {
        return ADMIN.queryForObject("select version from hr.appraisal where id = ?", Integer.class, appraisal);
    }

    int cycleVersion(UUID cycle) {
        return ADMIN.queryForObject("select version from hr.appraisal_cycle where id = ?", Integer.class, cycle);
    }

    UUID mixedTemplate(World w, String code) throws Exception {
        return id(body(postJson(w.hr(), BASE + "/appraisal-templates", """
                {"code":"%s","name":"Đánh giá năm","templateType":"MIXED","goalWeight":70,"competencyWeight":30,
                 "scoreMax":5,
                 "competencies":[{"code":"TEAM","name":"Làm việc nhóm","weight":50},
                                 {"code":"OWN","name":"Chủ động","weight":50}],
                 "ratingScale":[{"code":"A","name":"Xuất sắc","minScore":4.5,"guidePct":10},
                                {"code":"B","name":"Tốt","minScore":3.5,"guidePct":30},
                                {"code":"C","name":"Đạt","minScore":2.5,"guidePct":50},
                                {"code":"D","name":"Chưa đạt","minScore":0,"guidePct":10}]}""".formatted(code))
                .andExpect(status().isCreated())));
    }

    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void aCycleRunsFromGoalsToTheFinalLockedRatingAndPublishesAppraisalFinalised() throws Exception {
        Team t = team("apr-cycle");
        World w = t.w();
        // template and KPI library (BR-PPL-090/091)
        postJson(w.hr(), BASE + "/appraisal-templates", """
                {"code":"BAD","name":"x","templateType":"MIXED","goalWeight":60,"competencyWeight":30,
                 "ratingScale":[{"code":"A","minScore":0}]}""")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("weights-must-total-100"));
        UUID tpl = mixedTemplate(w, "Y2026");
        UUID kpi = id(body(postJson(w.hr(), BASE + "/kpis",
                "{\"code\":\"REV\",\"name\":\"Doanh thu\",\"unit\":\"VND\",\"direction\":\"HIGHER_BETTER\"}")
                .andExpect(status().isCreated())));
        postJson(w.hr(), BASE + "/kpis", "{\"code\":\"REV\",\"name\":\"x\"}").andExpect(status().isConflict());

        // cycle over the org unit; launch creates one appraisal per active employee, reviewer = line manager
        UUID cycle = id(body(postJson(w.hr(), BASE + "/appraisal-cycles", """
                {"code":"PA-2026","name":"Đánh giá năm 2026","cycleType":"ANNUAL","periodStart":"2026-01-01",
                 "periodEnd":"2026-12-31","templateId":"%s","population":{"orgUnitIds":["%s"]},
                 "goalSettingDue":"2026-02-15","selfReviewDue":"2026-12-10","managerReviewDue":"2026-12-20"}"""
                .formatted(tpl, w.unit().id())).andExpect(status().isCreated())
                .andExpect(jsonPath("$.phase").value("PLANNING"))));
        postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/launch", "{\"version\":0}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(2))
                .andExpect(jsonPath("$.cycle.phase").value("GOAL_SETTING"));
        UUID apr = ADMIN.queryForObject("select id from hr.appraisal where employment_id = ? and cycle_id = ?",
                UUID.class, t.emp().employmentId(), cycle);
        UUID mgrApr = ADMIN.queryForObject("select id from hr.appraisal where employment_id = ? and cycle_id = ?",
                UUID.class, t.manager().employmentId(), cycle);
        assertThat(ADMIN.queryForObject("select reviewer_employment_id from hr.appraisal where id = ?", UUID.class,
                apr)).isEqualTo(t.manager().employmentId());

        // company → org unit goal, cascaded to the unit's appraisals (BR-PPL-091)
        UUID company = id(body(postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/goals",
                "{\"goalLevel\":\"COMPANY\",\"title\":\"Tăng trưởng 20%\",\"kpiId\":\"" + kpi + "\"}")
                .andExpect(status().isCreated())));
        UUID unitGoal = id(body(postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/goals",
                "{\"goalLevel\":\"ORG_UNIT\",\"orgUnitId\":\"" + w.unit().id() + "\",\"parentGoalId\":\"" + company
                        + "\",\"title\":\"Doanh thu đơn vị 10 tỷ\",\"kpiId\":\"" + kpi
                        + "\",\"targetValue\":10000000000}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.unit").value("VND"))));
        postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/goals/" + unitGoal + "/cascade", "{\"weight\":60}")
                .andExpect(jsonPath("$.cascaded").value(2));

        // the employee completes the goals (OKR objective + key result) and submits them to the line manager
        String mine = body(mvc.perform(get(BASE + "/me/appraisals/" + apr).with(as(t.employeeUser())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.goals.length()").value(1)));
        UUID cascaded = UUID.fromString(JsonPath.read(mine, "$.goals[0].id"));
        assertThat(JsonPath.<String>read(mine, "$.goals[0].parentGoalId")).isEqualTo(unitGoal.toString());
        String goals = """
                {"version":%d,"goals":[
                  {"goalKind":"KPI","title":"Doanh thu cá nhân","kpiId":"%s","targetValue":2000000000,"weight":60,
                   "parentGoalId":"%s"},
                  {"goalKind":"OBJECTIVE","title":"Ra mắt sản phẩm mới","weight":40},
                  {"goalKind":"KEY_RESULT","title":"100 khách hàng dùng thử","targetValue":100,"parentIndex":1}]}""";
        putJson(t.employeeUser(), BASE + "/me/appraisals/" + apr + "/goals",
                goals.formatted(version(apr), kpi, unitGoal)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
        assertThat(ADMIN.queryForObject("select count(*) from hr.kpi_goal where id = ?", Integer.class, cascaded))
                .isZero();
        postJson(t.employeeUser(), BASE + "/me/appraisals/" + apr + "/goals/submit",
                "{\"version\":" + version(apr) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.goalsStatus").value("SUBMITTED"));
        putJson(t.employeeUser(), BASE + "/me/appraisals/" + apr + "/goals", goals.formatted(version(apr), kpi, unitGoal))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("goals-locked"));
        decide(t.managerUser(), apr, "APPROVE");
        assertThat(ADMIN.queryForObject("select goals_status from hr.appraisal where id = ?", String.class, apr))
                .isEqualTo("APPROVED");

        // OKR check-in: the key result's progress rolls up to the objective
        String detail = body(mvc.perform(get(BASE + "/me/appraisals/" + apr).with(as(t.employeeUser()))));
        UUID kr = UUID.fromString(JsonPath.read(detail, "$.goals[2].id"));
        UUID objective = UUID.fromString(JsonPath.read(detail, "$.goals[1].id"));
        UUID personalKpi = UUID.fromString(JsonPath.read(detail, "$.goals[0].id"));
        postJson(t.employeeUser(), BASE + "/me/appraisals/" + apr + "/goals/" + kr + "/checkins",
                "{\"actualValue\":50,\"comment\":\"Giữa năm\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.progressPct").value(50.0));
        assertThat(ADMIN.queryForObject("select progress_pct from hr.kpi_goal where id = ?", java.math.BigDecimal.class,
                objective)).isEqualByComparingTo("50");

        // self review in the self-review phase only
        String scores = """
                {"goalScores":{"%s":4,"%s":3},"competencyScores":{"TEAM":5,"OWN":3},"comment":"%s"}""";
        postJson(t.employeeUser(), BASE + "/me/appraisals/" + apr + "/self-review/submit",
                scores.formatted(personalKpi, objective, "Tự đánh giá"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("invalid-phase"));
        postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/phase",
                "{\"phase\":\"SELF_REVIEW\",\"version\":" + cycleVersion(cycle) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.phase").value("SELF_REVIEW"));
        postJson(t.employeeUser(), BASE + "/me/appraisals/" + apr + "/self-review/submit",
                "{\"goalScores\":{\"" + personalKpi + "\":4},\"competencyScores\":{}}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("score-missing"));
        postJson(t.employeeUser(), BASE + "/me/appraisals/" + apr + "/self-review/submit",
                scores.formatted(personalKpi, objective, "Tự đánh giá"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.overallScore").value(3.72));

        // manager review: the score proposes the rating; the employee does not see it before finalisation
        postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/phase",
                "{\"phase\":\"MANAGER_REVIEW\",\"version\":" + cycleVersion(cycle) + "}").andExpect(status().isOk());
        mvc.perform(post(BASE + "/appraisals/" + mgrApr + "/manager-review/submit").with(as(t.managerUser()))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound()); // own appraisal: not in the manager's DIRECT_REPORTS scope
        postJson(t.managerUser(), BASE + "/appraisals/" + apr + "/manager-review/submit",
                scores.formatted(personalKpi, objective, "Hoàn thành tốt"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.overallScore").value(3.72));
        assertThat(ADMIN.queryForMap("select manager_score, proposed_rating_code from hr.appraisal where id = ?", apr))
                .containsEntry("proposed_rating_code", "B");
        mvc.perform(get(BASE + "/me/appraisals/" + apr).with(as(t.employeeUser())))
                .andExpect(jsonPath("$.appraisal.managerScore").doesNotExist())
                .andExpect(jsonPath("$.reviews.length()").value(1));
        mvc.perform(get(BASE + "/appraisals/team").with(as(t.managerUser())))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(apr.toString()));

        // calibration needs every open appraisal reviewed: the manager's own one is cancelled by HR
        postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/phase",
                "{\"phase\":\"CALIBRATION\",\"version\":" + cycleVersion(cycle) + "}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("manager-reviews-missing"));
        postJson(w.hr(), BASE + "/appraisals/" + mgrApr + "/cancel", "{\"version\":" + version(mgrApr) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/phase",
                "{\"phase\":\"CALIBRATION\",\"version\":" + cycleVersion(cycle) + "}").andExpect(status().isOk());
        mvc.perform(get(BASE + "/appraisal-cycles/" + cycle + "/distribution").with(as(w.hr())))
                .andExpect(jsonPath("$.counts.B").value(1)).andExpect(jsonPath("$.deviations.length()").value(4));
        UUID session = id(body(postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/calibration-sessions",
                "{\"name\":\"Hội đồng hiệu chỉnh khối KD\",\"participants\":\"GĐ, HRBP\"}")
                .andExpect(status().isCreated())));
        postJson(w.hr(), BASE + "/appraisal-cycles/appraisals/" + apr + "/calibrate",
                "{\"ratingCode\":\"A\",\"version\":" + version(apr) + "}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("calibration-reason-required"));
        postJson(w.hr(), BASE + "/appraisal-cycles/appraisals/" + apr + "/calibrate",
                "{\"ratingCode\":\"A\",\"score\":4.5,\"sessionId\":\"" + session
                        + "\",\"reason\":\"Đóng góp dự án trọng điểm\",\"version\":" + version(apr) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.ratingCode").value("A"));

        // finalise: rating locked, one AppraisalFinalised per appraisal, no PII
        postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/finalise", "{\"version\":" + cycleVersion(cycle) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.finalised").value(1))
                .andExpect(jsonPath("$.cycle.phase").value("CLOSED"));
        List<String> ev = events(w.tenant(), "people.AppraisalFinalised");
        assertThat(ev).hasSize(1);
        assertThat(JsonPath.<String>read(ev.getFirst(), "$.ratingCode")).isEqualTo("A");
        assertThat(JsonPath.<Double>read(ev.getFirst(), "$.score")).isEqualTo(4.5);
        assertThat(JsonPath.<String>read(ev.getFirst(), "$.cycleCode")).isEqualTo("PA-2026");
        assertThat(ev.getFirst()).doesNotContain("Trần").doesNotContain("Hoàn thành tốt");
        assertThat(ADMIN.queryForObject("select status from hr.appraisal_calibration_session where id = ?",
                String.class, session)).isEqualTo("CLOSED");
        postJson(t.managerUser(), BASE + "/appraisals/" + apr + "/manager-review/submit",
                scores.formatted(personalKpi, objective, "x")).andExpect(status().isConflict());

        // the employee sees the final result and acknowledges it once
        mvc.perform(get(BASE + "/me/appraisals/" + apr).with(as(t.employeeUser())))
                .andExpect(jsonPath("$.appraisal.ratingCode").value("A"))
                .andExpect(jsonPath("$.reviews.length()").value(2));
        postJson(t.employeeUser(), BASE + "/me/appraisals/" + apr + "/acknowledge", "{\"comment\":\"Đồng ý\"}")
                .andExpect(status().isOk());
        postJson(t.employeeUser(), BASE + "/me/appraisals/" + apr + "/acknowledge", "{}")
                .andExpect(status().isConflict());

        // tenant isolation: another tenant's HR sees nothing
        TestUser stranger = PPL.hrAdmin(FIX.tenant("apr-other"));
        mvc.perform(get(BASE + "/appraisals/" + apr).with(as(stranger))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/appraisal-cycles/" + cycle).with(as(stranger))).andExpect(status().isNotFound());
    }

    @Test
    void theProbationAppraisalLeadsToTheProbationResult() throws Exception {
        Team t = team("apr-probation");
        World w = t.w();
        UUID contract = signedContract(w, t.emp().employmentId(), "{\"contractTypeCode\":\"DEFINITE\","
                + "\"startDate\":\"2025-01-01\",\"endDate\":\"2025-12-31\",\"probationDays\":30,"
                + "\"probationLevelCode\":\"INTERMEDIATE\"}");
        UUID kpiTpl = mixedTemplate(w, "Y-KPI");
        UUID tpl = id(body(postJson(w.hr(), BASE + "/appraisal-templates", """
                {"code":"TV","name":"Đánh giá thử việc","templateType":"PROBATION",
                 "competencies":[{"code":"SKILL","name":"Chuyên môn","weight":60},
                                 {"code":"ATT","name":"Thái độ","weight":40}],
                 "ratingScale":[{"code":"DAT","name":"Đạt","minScore":3},{"code":"KDAT","name":"Không đạt","minScore":0}]}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.goalWeight").value(0))));

        String start = BASE + "/contracts/" + contract + "/probation-appraisal";
        postJson(w.hr(), start, "{\"templateId\":\"" + kpiTpl + "\"}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("invalid-template"));
        UUID apr = id(body(postJson(w.hr(), start, "{\"templateId\":\"" + tpl + "\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.appraisalType").value("PROBATION"))
                .andExpect(jsonPath("$.status").value("MANAGER_REVIEW"))
                .andExpect(jsonPath("$.periodEnd").value("2025-01-30"))
                .andExpect(jsonPath("$.reviewerEmploymentId").value(t.manager().employmentId().toString()))));
        postJson(w.hr(), start, "{\"templateId\":\"" + tpl + "\"}").andExpect(status().isConflict());

        // the manager review needs the recommendation
        postJson(t.managerUser(), BASE + "/appraisals/" + apr + "/manager-review/submit",
                "{\"competencyScores\":{\"SKILL\":2,\"ATT\":3}}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("recommendation-required"));
        postJson(t.managerUser(), BASE + "/appraisals/" + apr + "/manager-review/submit",
                "{\"competencyScores\":{\"SKILL\":2,\"ATT\":3},\"recommendation\":\"FAIL\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.overallScore").value(2.4));
        postJson(w.hr(), BASE + "/appraisals/" + apr + "/probation-result", "{\"version\":" + version(apr) + "}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not-finalised"));
        postJson(w.hr(), BASE + "/appraisals/" + apr + "/finalise", "{\"version\":" + version(apr) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FINALISED"))
                .andExpect(jsonPath("$.ratingCode").value("KDAT"));
        assertThat(JsonPath.<String>read(events(w.tenant(), "people.AppraisalFinalised").getFirst(),
                "$.recommendation")).isEqualTo("FAIL");

        // the result of BR-PPL-052 follows the recommendation: decision + ProbationCompleted(FAIL)
        postJson(w.hr(), BASE + "/appraisals/" + apr + "/probation-result",
                "{\"resultDate\":\"2025-01-28\",\"version\":" + version(apr) + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.contract.probationResult").value("FAIL"));
        assertThat(ADMIN.queryForObject("select probation_result from hr.contract where id = ?", String.class,
                contract)).isEqualTo("FAIL");
        assertThat(ADMIN.queryForObject("select probation_decision_id is not null from hr.appraisal where id = ?",
                Boolean.class, apr)).isTrue();
        assertThat(events(w.tenant(), "people.ProbationCompleted")).hasSize(1);
    }

    /** CORE-P2-39: an org unit in the cycle population takes its sub-units as of the launch date. */
    @Test
    void theOrgUnitPopulationIncludesTheSubUnits() throws Exception {
        Team t = team("apr-subtree");
        World w = t.w();
        var sub = FIX.orgUnit(w.tenant(), "SUB-" + w.tenant().toString().substring(30), w.unit(), w.le(), null,
                vn.yourhrm.support.TestFixtures.EPOCH, null);
        PPL.employee(w.tenant(), w.le(), sub, "Phạm", "Con", java.time.LocalDate.of(2024, 1, 2));
        UUID tpl = mixedTemplate(w, "SUBTREE");
        UUID cycle = id(body(postJson(w.hr(), BASE + "/appraisal-cycles", """
                {"code":"PA-SUB","name":"Đánh giá","cycleType":"ANNUAL","periodStart":"2026-01-01",
                 "periodEnd":"2026-12-31","templateId":"%s","population":{"orgUnitIds":["%s"]}}"""
                .formatted(tpl, w.unit().id())).andExpect(status().isCreated())));
        postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/launch", "{\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.created").value(3));
    }
}
