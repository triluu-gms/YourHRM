package vn.yourhrm.recruitment.selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.interview.InterviewJobs;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Scorecards (BR-REC-036: independent submission, blind until submitted, observers do not score) and the interview
 * jobs (BR-REC-035 reminders, BR-REC-037 overdue chasing).
 */
class ScorecardIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    static final String GOOD = """
            {"ratings":[{"criterion":"COMM","rating":4,"note":"rõ ràng"},{"criterion":"TECH","rating":5}],
             "overallRecommendation":"YES","comment":"Phù hợp"}""";

    @Autowired
    InterviewJobs jobs;

    ResultActions send(TestUser u, String method, String path, String json) throws Exception {
        var b = "PUT".equals(method) ? put(BASE + path) : post(BASE + path);
        return mvc.perform(b.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    UUID interview(SelectionWorld w, TestUser lead, TestUser member, TestUser observer) throws Exception {
        String json = send(w.recruiter, "POST", "/applications/" + w.application().application() + "/interviews", """
                {"interviewType":"ONSITE","startAt":"%s","panel":[{"userAccountId":"%s","panelRole":"LEAD"},
                 {"userAccountId":"%s"},{"userAccountId":"%s","panelRole":"OBSERVER"}]}"""
                .formatted(InterviewIT.slot(0), lead.userId(), member.userId(), observer.userId()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(json, "$.interview.id"));
    }

    @Test
    void panelistsScoreIndependentlyAndSeeOthersOnlyAfterSubmitting() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-sc1");
        TestUser a = w.employee("a", RecruitmentPermissions.SCORECARD_SUBMIT);
        TestUser b = w.employee("b", RecruitmentPermissions.SCORECARD_SUBMIT);
        TestUser o = w.employee("o", RecruitmentPermissions.SCORECARD_SUBMIT);
        UUID id = interview(w, a, b, o);

        // before the interview: a draft is fine, a submission is not
        send(a, "PUT", "/my/interviews/" + id + "/scorecard", "{\"ratings\":[{\"criterion\":\"COMM\",\"rating\":3}]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.mine").value(true));
        send(a, "POST", "/my/interviews/" + id + "/scorecard/submit", GOOD).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("interview-not-started"));
        ADMIN.update("update rec.interview set scheduled_start_at = now() - interval '2 hours', "
                + "scheduled_end_at = now() - interval '1 hour' where id = ?", id);

        // validation
        send(a, "POST", "/my/interviews/" + id + "/scorecard/submit",
                "{\"ratings\":[{\"criterion\":\"COMM\",\"rating\":6}],\"overallRecommendation\":\"YES\"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("invalid-rating"));
        send(a, "POST", "/my/interviews/" + id + "/scorecard/submit",
                "{\"ratings\":[{\"criterion\":\"COMM\",\"rating\":4}]}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("recommendation-required"));
        send(o, "POST", "/my/interviews/" + id + "/scorecard/submit", GOOD)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("observer-no-scorecard"));

        // b sees nothing of a's draft
        mvc.perform(get(BASE + "/my/interviews/" + id + "/scorecards").with(as(b))).andExpect(status().isOk())
                .andExpect(jsonPath("$.scorecards", hasSize(0))).andExpect(jsonPath("$.hiddenCount").value(0))
                .andExpect(jsonPath("$.pending", hasSize(2))).andExpect(jsonPath("$.blind").value(true));
        send(a, "POST", "/my/interviews/" + id + "/scorecard/submit", GOOD).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUBMITTED")).andExpect(jsonPath("$.submittedAt").exists());
        send(a, "PUT", "/my/interviews/" + id + "/scorecard", GOOD).andExpect(status().isConflict());
        // blind: b knows one is submitted but cannot read it
        mvc.perform(get(BASE + "/my/interviews/" + id + "/scorecards").with(as(b))).andExpect(status().isOk())
                .andExpect(jsonPath("$.scorecards", hasSize(0))).andExpect(jsonPath("$.hiddenCount").value(1))
                .andExpect(jsonPath("$.pending", hasSize(1)));
        // the recruiter (rec.scorecard.view) reads every submitted scorecard
        mvc.perform(get(BASE + "/interviews/" + id + "/scorecards").with(as(w.recruiter))).andExpect(status().isOk())
                .andExpect(jsonPath("$.scorecards", hasSize(1)))
                .andExpect(jsonPath("$.scorecards[0].overallRecommendation").value("YES"))
                .andExpect(jsonPath("$.scorecards[0].ratings", hasSize(2)));
        send(b, "POST", "/my/interviews/" + id + "/scorecard/submit", GOOD.replace("YES", "MIXED"))
                .andExpect(status().isOk());
        mvc.perform(get(BASE + "/my/interviews/" + id + "/scorecards").with(as(b))).andExpect(status().isOk())
                .andExpect(jsonPath("$.scorecards", hasSize(2))).andExpect(jsonPath("$.hiddenCount").value(0))
                .andExpect(jsonPath("$.pending", hasSize(0)));
        // somebody outside the panel without the view permission
        TestUser x = w.employee("x", RecruitmentPermissions.SCORECARD_SUBMIT);
        mvc.perform(get(BASE + "/my/interviews/" + id + "/scorecards").with(as(x))).andExpect(status().isNotFound());
    }

    @Test
    void remindsBeforeTheInterviewAndChasesOverdueScorecards() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-sc2");
        TestUser a = w.employee("a", RecruitmentPermissions.SCORECARD_SUBMIT);
        TestUser b = w.employee("b", RecruitmentPermissions.SCORECARD_SUBMIT);
        TestUser o = w.employee("o");
        UUID soon = interview(w, a, b, o);
        ADMIN.update("update rec.interview set scheduled_start_at = now() + interval '50 minutes', "
                + "scheduled_end_at = now() + interval '110 minutes' where id = ?", soon);
        TenantContext ctx = new TenantContext(w.tenant, null, "rec-job-it", null, null);
        Instant now = Instant.now();
        assertThat(TenantContext.callWith(ctx, () -> jobs.remind(now))).isEqualTo(1);
        assertThat(ADMIN.queryForObject("select reminders_sent::text from rec.interview where id = ?", String.class,
                soon)).isEqualTo("[1440, 60]");
        assertThat(TenantContext.callWith(ctx, () -> jobs.remind(now.plusSeconds(60)))).isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and event_code = 'rec.InterviewReminder'""",
                Integer.class, w.tenant)).isEqualTo(3);

        // held yesterday, due an hour ago: a submitted, b is chased once, the observer never
        UUID held = interview(w, a, b, o);
        ADMIN.update("""
                update rec.interview set scheduled_start_at = now() - interval '26 hours',
                       scheduled_end_at = now() - interval '25 hours', scorecard_due_at = now() - interval '1 hour',
                       status = 'COMPLETED', completed_at = now() - interval '25 hours' where id = ?""", held);
        send(a, "POST", "/my/interviews/" + held + "/scorecard/submit", GOOD).andExpect(status().isOk());
        assertThat(TenantContext.callWith(ctx, () -> jobs.chase(now))).isEqualTo(1);
        assertThat(TenantContext.callWith(ctx, () -> jobs.chase(now.plus(2, ChronoUnit.HOURS)))).isZero();
        assertThat(TenantContext.callWith(ctx, () -> jobs.chase(now.plus(25, ChronoUnit.HOURS)))).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select chase_count from rec.interview_panel where interview_id = ? and user_account_id = ?""",
                Integer.class, held, b.userId())).isEqualTo(2);
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and event_code = 'rec.ScorecardOverdue'
                   and recipient_user_id = ?""", Integer.class, w.tenant, b.userId())).isEqualTo(2);
        assertThat(jobs.tenants()).contains(w.tenant);
    }
}
