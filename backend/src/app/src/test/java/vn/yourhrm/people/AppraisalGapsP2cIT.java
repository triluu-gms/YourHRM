package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
 * P2C Dev8: the appraisal gaps of report 2026-12-29-p2c-dev2 §2 as decided by PM/BA (PPL-P2C-05..08): read access
 * with any of the four appraisal permissions, the peer review, the goal reopening.
 */
class AppraisalGapsP2cIT extends ContractTestBase {

    static final String BASE = "/api/v1/people";

    record Team(World w, Employee manager, Employee emp, TestUser managerUser, TestUser employeeUser) {
    }

    record Launched(Team t, UUID cycle, UUID apr, UUID mgrApr, UUID kpi, UUID companyGoal, UUID unitGoal) {
    }

    Team team(String slug) {
        World w = world(slug);
        Employee manager = w.emp();
        Employee emp = PPL.employee(w.tenant(), w.le(), w.unit(), manager, "Trần", "Bình", HIRE);
        TestUser managerUser = PPL.userWith(w.tenant(), "DIRECT_REPORTS", List.of(),
                PeoplePermissions.APPRAISAL_REVIEW);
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

    int version(UUID appraisal) {
        return ADMIN.queryForObject("select version from hr.appraisal where id = ?", Integer.class, appraisal);
    }

    int cycleVersion(UUID cycle) {
        return ADMIN.queryForObject("select version from hr.appraisal_cycle where id = ?", Integer.class, cycle);
    }

    void phase(Launched l, String phase) throws Exception {
        postJson(l.t().w().hr(), BASE + "/appraisal-cycles/" + l.cycle() + "/phase",
                "{\"phase\":\"" + phase + "\",\"version\":" + cycleVersion(l.cycle()) + "}")
                .andExpect(status().isOk());
    }

    /** A launched annual cycle over the unit with a company goal and a unit goal; peer reviews as asked. */
    Launched launched(String slug, boolean peers) throws Exception {
        Team t = team(slug);
        World w = t.w();
        UUID tpl = id(body(postJson(w.hr(), BASE + "/appraisal-templates", """
                {"code":"Y","name":"Đánh giá năm","templateType":"MIXED","goalWeight":70,"competencyWeight":30,
                 "scoreMax":5,
                 "competencies":[{"code":"TEAM","name":"Làm việc nhóm","weight":100}],
                 "ratingScale":[{"code":"A","name":"Tốt","minScore":3},{"code":"B","name":"Đạt","minScore":0}]}""")
                .andExpect(status().isCreated())));
        UUID kpi = id(body(postJson(w.hr(), BASE + "/kpis",
                "{\"code\":\"REV\",\"name\":\"Doanh thu\",\"unit\":\"VND\",\"direction\":\"HIGHER_BETTER\"}")
                .andExpect(status().isCreated())));
        UUID cycle = id(body(postJson(w.hr(), BASE + "/appraisal-cycles", """
                {"code":"PA","name":"Đánh giá năm","cycleType":"ANNUAL","periodStart":"2026-01-01",
                 "periodEnd":"2026-12-31","templateId":"%s","population":{"orgUnitIds":["%s"]},
                 "peerReviewEnabled":%s}""".formatted(tpl, w.unit().id(), peers))
                .andExpect(status().isCreated())));
        postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/launch", "{\"version\":0}")
                .andExpect(status().isOk());
        UUID apr = ADMIN.queryForObject("select id from hr.appraisal where employment_id = ? and cycle_id = ?",
                UUID.class, t.emp().employmentId(), cycle);
        UUID mgrApr = ADMIN.queryForObject("select id from hr.appraisal where employment_id = ? and cycle_id = ?",
                UUID.class, t.manager().employmentId(), cycle);
        UUID company = id(body(postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/goals",
                "{\"goalLevel\":\"COMPANY\",\"title\":\"Tăng trưởng 20%\"}").andExpect(status().isCreated())));
        UUID unitGoal = id(body(postJson(w.hr(), BASE + "/appraisal-cycles/" + cycle + "/goals",
                "{\"goalLevel\":\"ORG_UNIT\",\"orgUnitId\":\"" + w.unit().id() + "\",\"parentGoalId\":\"" + company
                        + "\",\"title\":\"Doanh thu đơn vị\"}").andExpect(status().isCreated())));
        return new Launched(t, cycle, apr, mgrApr, kpi, company, unitGoal);
    }

    // ------------------------------------------------------------------------------------------------ PPL-P2C-05

    @Test
    void anyAppraisalPermissionReadsWithinItsScope() throws Exception {
        Launched l = launched("p2c05-read", false);
        World w = l.t().w();
        // HR with view + update only (no review): the appraisal, the KPI library, the cycle goals and appraisals
        TestUser hrViewer = PPL.userWith(w.tenant(), "TENANT", List.of(), PeoplePermissions.APPRAISAL_VIEW,
                PeoplePermissions.APPRAISAL_UPDATE);
        mvc.perform(get(BASE + "/appraisals/" + l.apr()).with(as(hrViewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.appraisal.id").value(l.apr().toString()));
        mvc.perform(get(BASE + "/kpis").with(as(hrViewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get(BASE + "/appraisal-cycles/" + l.cycle() + "/goals").with(as(hrViewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get(BASE + "/appraisal-cycles/" + l.cycle() + "/appraisals").with(as(hrViewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        // calibrate only, scoped to another unit: the permission is held, the employee is out of scope
        var other = FIX.orgUnit(w.tenant(), "OTHER", null, w.le(), null, vn.yourhrm.support.TestFixtures.EPOCH,
                null);
        TestUser outsider = PPL.userWith(w.tenant(), "ORG_UNIT", List.of(other.id()),
                PeoplePermissions.APPRAISAL_CALIBRATE);
        mvc.perform(get(BASE + "/appraisals/" + l.apr()).with(as(outsider))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/appraisal-cycles/" + l.cycle() + "/appraisals").with(as(outsider)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(BASE + "/kpis").with(as(outsider))).andExpect(status().isOk());
        // none of the four: 403 everywhere
        mvc.perform(get(BASE + "/appraisals/" + l.apr()).with(as(l.t().employeeUser())))
                .andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/kpis").with(as(l.t().employeeUser()))).andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/appraisal-cycles/" + l.cycle() + "/goals").with(as(l.t().employeeUser())))
                .andExpect(status().isForbidden());
        // the line manager (review, direct reports) reads the report's appraisal, not their own
        mvc.perform(get(BASE + "/appraisals/" + l.apr()).with(as(l.t().managerUser()))).andExpect(status().isOk());
        mvc.perform(get(BASE + "/appraisals/" + l.mgrApr()).with(as(l.t().managerUser())))
                .andExpect(status().isNotFound());

        // the employee: active KPIs and the company / own-unit goals of the cycle, through self-service
        postJson(w.hr(), BASE + "/kpis", "{\"code\":\"OLD\",\"name\":\"Cũ\",\"active\":false}")
                .andExpect(status().isCreated());
        mvc.perform(get(BASE + "/me/kpis").with(as(l.t().employeeUser())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].code").value("REV")).andExpect(jsonPath("$[0].direction").doesNotExist());
        mvc.perform(get(BASE + "/me/appraisals/" + l.apr() + "/cycle-goals").with(as(l.t().employeeUser())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get(BASE + "/me/appraisals/" + l.mgrApr() + "/cycle-goals").with(as(l.t().employeeUser())))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------------------------------------ PPL-P2C-06

    @Test
    void peersReadTheirOwnReviewOnlyAndAreNeverScored() throws Exception {
        Launched l = launched("p2c06-peer", true);
        Team t = l.t();
        World w = t.w();
        String apr = BASE + "/appraisals/" + l.apr();
        // the manager sets and approves the goals
        putJson(t.managerUser(), apr + "/goals", """
                {"version":%d,"goals":[{"goalKind":"KPI","title":"Doanh thu","kpiId":"%s","targetValue":100,
                  "weight":100}]}""".formatted(version(l.apr()), l.kpi())).andExpect(status().isOk());
        postJson(t.managerUser(), apr + "/goals/submit", "{\"version\":" + version(l.apr()) + "}")
                .andExpect(status().isOk());
        UUID goal = ADMIN.queryForObject("select id from hr.kpi_goal where appraisal_id = ?", UUID.class, l.apr());

        Employee colleague = PPL.employee(w.tenant(), w.le(), w.unit(), t.manager(), "Lê", "Chi", HIRE);
        TestUser colleagueUser = PPL.userWith(w.tenant(), "SELF", List.of(), PeoplePermissions.ESS_VIEW,
                PeoplePermissions.ESS_REQUEST);
        PPL.link(colleagueUser, colleague);
        Employee other = PPL.employee(w.tenant(), w.le(), w.unit(), t.manager(), "Phạm", "Dũng", HIRE);
        TestUser otherUser = PPL.userWith(w.tenant(), "SELF", List.of(), PeoplePermissions.ESS_VIEW,
                PeoplePermissions.ESS_REQUEST);
        PPL.link(otherUser, other);

        // neither the appraisee nor the reviewing manager is a peer
        postJson(t.managerUser(), apr + "/peer-reviewers", "{\"employmentIds\":[\"" + t.emp().employmentId() + "\"]}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("invalid-peer"));
        postJson(w.hr(), apr + "/peer-reviewers", "{\"employmentIds\":[\"" + t.manager().employmentId() + "\"]}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("invalid-peer"));
        // at most 10
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 11; i++) {
            Employee e = PPL.employee(w.tenant(), w.le(), w.unit(), t.manager(), "Peer", "N" + i, HIRE);
            many.append(i == 0 ? "" : ",").append('"').append(e.employmentId()).append('"');
        }
        postJson(w.hr(), apr + "/peer-reviewers", "{\"employmentIds\":[" + many + "]}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("too-many-peers"));
        // HR names two peers; the employee cannot
        postJson(t.employeeUser(), apr + "/peer-reviewers", "{\"employmentIds\":[\"" + colleague.employmentId()
                + "\"]}").andExpect(status().isForbidden());
        postJson(w.hr(), apr + "/peer-reviewers", "{\"employmentIds\":[\"" + colleague.employmentId() + "\",\""
                + other.employmentId() + "\"]}").andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        UUID review = ADMIN.queryForObject("""
                select id from hr.appraisal_review where appraisal_id = ? and reviewer_employment_id = ?""", UUID.class,
                l.apr(), colleague.employmentId());
        UUID otherReview = ADMIN.queryForObject("""
                select id from hr.appraisal_review where appraisal_id = ? and reviewer_employment_id = ?""", UUID.class,
                l.apr(), other.employmentId());

        // the peer reads the minimum context of their own review only
        mvc.perform(get(BASE + "/me/peer-reviews/" + review).with(as(colleagueUser))).andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeNo").value(ADMIN.queryForObject(
                        "select employee_no from hr.employment where id = ?", String.class, t.emp().employmentId())))
                .andExpect(jsonPath("$.goals.length()").value(1))
                .andExpect(jsonPath("$.goals[0].targetValue").value(100))
                .andExpect(jsonPath("$.goals[0].actualValue").doesNotExist())
                .andExpect(jsonPath("$.template.code").value("Y"))
                .andExpect(jsonPath("$.review.id").value(review.toString()))
                .andExpect(jsonPath("$.reviews").doesNotExist()).andExpect(jsonPath("$.checkins").doesNotExist())
                .andExpect(jsonPath("$.managerScore").doesNotExist());
        mvc.perform(get(BASE + "/me/peer-reviews/" + otherReview).with(as(colleagueUser)))
                .andExpect(status().isNotFound());

        // the peer submits; a submitted peer review stays, a draft request is withdrawn
        phase(l, "MID_REVIEW");
        phase(l, "SELF_REVIEW");
        postJson(colleagueUser, BASE + "/me/appraisals/" + l.apr() + "/peer-review/submit",
                "{\"goalScores\":{\"" + goal + "\":4},\"competencyScores\":{\"TEAM\":5},\"comment\":\"Tốt\",\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.overallScore").value(4.3));
        mvc.perform(delete(apr + "/peer-reviewers/" + review).with(as(t.managerUser())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("peer-review-submitted"));
        mvc.perform(delete(apr + "/peer-reviewers/" + otherReview).with(as(t.managerUser())))
                .andExpect(status().isNoContent());
        mvc.perform(get(BASE + "/me/peer-reviews/" + otherReview).with(as(otherUser)))
                .andExpect(status().isNotFound());

        // the manager sees the peer average for reference; the employee never sees peers; nothing is scored
        mvc.perform(get(apr).with(as(t.managerUser()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.appraisal.peerAverage").value(4.3))
                .andExpect(jsonPath("$.appraisal.peersSubmitted").value(1))
                .andExpect(jsonPath("$.appraisal.peersInvited").value(1))
                .andExpect(jsonPath("$.reviews[?(@.reviewerType == 'PEER')].reviewerName").value("Lê Chi"));
        mvc.perform(get(BASE + "/me/appraisals/" + l.apr()).with(as(t.employeeUser()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.appraisal.peerAverage").doesNotExist())
                .andExpect(jsonPath("$.reviews[?(@.reviewerType == 'PEER')]").isEmpty());
        mvc.perform(get(BASE + "/me/appraisals").with(as(t.employeeUser())))
                .andExpect(jsonPath("$[0].peerAverage").doesNotExist());
        assertThat(ADMIN.queryForMap("select self_score, manager_score, score from hr.appraisal where id = ?",
                l.apr()).values()).containsOnlyNulls();
    }

    // ------------------------------------------------------------------------------------------------ PPL-P2C-08

    @Test
    void reopenedGoalsSupersedeGoalsWithCheckins() throws Exception {
        Launched l = launched("p2c08-reopen", false);
        Team t = l.t();
        String me = BASE + "/me/appraisals/" + l.apr();
        String goals = """
                {"version":%d,"goals":[
                  {"goalKind":"KPI","title":"Doanh thu","kpiId":"%s","targetValue":100,"weight":60},
                  {"goalKind":"OBJECTIVE","title":"Sản phẩm mới","weight":40}]}""";
        putJson(t.employeeUser(), me + "/goals", goals.formatted(version(l.apr()), l.kpi())).andExpect(status().isOk());
        postJson(t.employeeUser(), me + "/goals/submit", "{\"version\":" + version(l.apr()) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.goalsStatus").value("SUBMITTED"));
        UUID instance = ADMIN.queryForObject("select goals_workflow_instance_id from hr.appraisal where id = ?",
                UUID.class, l.apr());
        assertThat(instance).isNotNull();

        String reopen = BASE + "/appraisals/" + l.apr() + "/goals/reopen";
        // the employee cannot reopen; the reason is required
        postJson(t.employeeUser(), reopen, "{\"reason\":\"x\",\"version\":" + version(l.apr()) + "}")
                .andExpect(status().isForbidden());
        postJson(t.managerUser(), reopen, "{\"reason\":\" \",\"version\":" + version(l.apr()) + "}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("reason-required"));
        // the line manager reopens a pending proposal: the approval is cancelled
        postJson(t.managerUser(), reopen, "{\"reason\":\"Sửa chỉ tiêu\",\"version\":" + version(l.apr()) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.goalsStatus").value("RETURNED"))
                .andExpect(jsonPath("$.goalsReopenReason").value("Sửa chỉ tiêu"));
        assertThat(ADMIN.queryForObject("select status from core.workflow_instance where id = ?", String.class,
                instance)).isEqualTo("CANCELLED");
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where object_id = ? and action = 'APPRAISAL_GOALS_REOPENED'""",
                Integer.class, l.apr())).isEqualTo(1);

        // the manager sets the goals (approved at once); the employee records progress on the KPI
        String detail = body(mvc.perform(get(me).with(as(t.employeeUser()))).andExpect(status().isOk()));
        UUID kpiGoal = UUID.fromString(JsonPath.read(detail, "$.goals[0].id"));
        UUID objective = UUID.fromString(JsonPath.read(detail, "$.goals[1].id"));
        postJson(t.managerUser(), BASE + "/appraisals/" + l.apr() + "/goals/submit",
                "{\"version\":" + version(l.apr()) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.goalsStatus").value("APPROVED"));
        postJson(t.employeeUser(), me + "/goals/" + kpiGoal + "/checkins", "{\"actualValue\":30}")
                .andExpect(status().isCreated());

        // mid-year HR reopens; the objective is resent unchanged (kept by id), the KPI's target changes
        phase(l, "MID_REVIEW");
        postJson(l.t().w().hr(), reopen, "{\"reason\":\"Thị trường thay đổi\",\"version\":" + version(l.apr())
                + "}").andExpect(status().isOk());
        String changed = """
                {"version":%d,"goals":[
                  {"id":"%s","goalKind":"KPI","title":"Doanh thu","kpiId":"%s","targetValue":80,"weight":50},
                  {"id":"%s","goalKind":"OBJECTIVE","title":"Sản phẩm mới","weight":50}]}""";
        putJson(t.employeeUser(), me + "/goals", changed.formatted(version(l.apr()), kpiGoal, l.kpi(), objective))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        assertThat(ADMIN.queryForMap("select status, superseded_reason from hr.kpi_goal where id = ?", kpiGoal))
                .containsEntry("status", "SUPERSEDED").containsEntry("superseded_reason", "Thị trường thay đổi");
        assertThat(ADMIN.queryForObject("select count(*) from hr.kpi_goal_checkin where goal_id = ?", Integer.class,
                kpiGoal)).isEqualTo(1);
        // the objective had no check-in: replaced by a new row like any goal without progress
        assertThat(ADMIN.queryForObject("""
                select count(*) from hr.kpi_goal where appraisal_id = ? and status = 'ACTIVE'""", Integer.class,
                l.apr())).isEqualTo(2);
        mvc.perform(get(me).with(as(t.employeeUser()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.goals.length()").value(3))
                .andExpect(jsonPath("$.appraisal.goalsStatus").value("RETURNED"));
        postJson(t.employeeUser(), me + "/goals/" + kpiGoal + "/checkins", "{\"actualValue\":40}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("goal-superseded"));
        // 100 % over ACTIVE goals only (the superseded KPI's 60 does not count)
        postJson(t.employeeUser(), me + "/goals/submit", "{\"version\":" + version(l.apr()) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.goalsStatus").value("SUBMITTED"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where object_id = ? and action = 'APPRAISAL_GOAL_SUPERSEDED'""",
                Integer.class, l.apr())).isEqualTo(1);

        // closed from the self-review phase on
        phase(l, "SELF_REVIEW");
        postJson(t.managerUser(), reopen, "{\"reason\":\"Muộn\",\"version\":" + version(l.apr()) + "}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("goals-reopen-closed"));
    }
}
