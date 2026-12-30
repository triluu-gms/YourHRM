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
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.recruitment.internal.interview.AssessmentService;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/** Assessments (BR-REC-038): assign, result from the pass mark, result validity, expiry, cancel, data scope. */
class AssessmentIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";

    @Autowired
    AssessmentService service;

    @Test
    void assignsRecordsResultsAndExpires() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-as1");
        SelectionWorld.App app = w.application();
        String path = BASE + "/applications/" + app.application() + "/assessments";
        Instant due = Instant.now().plus(3, ChronoUnit.DAYS);

        mvc.perform(post(path).with(as(w.recruiter)).contentType(MediaType.APPLICATION_JSON).content("""
                {"provider":"TESTGORILLA","assessmentName":"Logic test"}""")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("invite-url-required"));
        String created = mvc.perform(post(path).with(as(w.recruiter)).contentType(MediaType.APPLICATION_JSON).content("""
                {"assessmentName":"Bài test Java","dueAt":"%s","maxScore":100,"passMark":70}""".formatted(due)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.provider").value("INTERNAL"))
                .andExpect(jsonPath("$.status").value("ASSIGNED")).andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(created, "$.id"));

        mvc.perform(put(BASE + "/assessments/" + id + "/result").with(as(w.recruiter))
                .contentType(MediaType.APPLICATION_JSON).content("{\"score\":120}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("invalid-score"));
        UUID doc = FIX.document(w.tenant, "Kết quả bài test");
        mvc.perform(put(BASE + "/assessments/" + id + "/result").with(as(w.recruiter))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"score\":72.5,\"resultDocumentId\":\"%s\",\"expiresOn\":\"%s\"}"
                                .formatted(doc, LocalDate.now().plusMonths(6))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("PASS"))
                .andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.valid").value(true));
        // the validity is over: still COMPLETED, no longer valid
        ADMIN.update("update rec.assessment set expires_on = current_date - 1 where id = ?", id);
        mvc.perform(get(BASE + "/assessments/" + id).with(as(w.recruiter))).andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false));

        // a third-party one, overdue: expired by the job; then it cannot be cancelled
        String other = mvc.perform(post(path).with(as(w.recruiter)).contentType(MediaType.APPLICATION_JSON).content("""
                {"provider":"testgorilla","assessmentName":"Logic","inviteUrl":"https://example.invalid/t/1",
                 "dueAt":"%s"}""".formatted(due))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID second = UUID.fromString(JsonPath.read(other, "$.id"));
        ADMIN.update("update rec.assessment set due_at = now() - interval '1 hour' where id = ?", second);
        TenantContext ctx = new TenantContext(w.tenant, null, "rec-job-it", null, null);
        assertThat(TenantContext.callWith(ctx, () -> service.expire(Instant.now()))).isEqualTo(1);
        mvc.perform(post(BASE + "/assessments/" + second + "/cancel").with(as(w.recruiter)))
                .andExpect(status().isConflict());

        // a third one is cancelled; explicit INCONCLUSIVE is refused afterwards
        String third = mvc.perform(post(path).with(as(w.recruiter)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"assessmentName\":\"Phỏng vấn tình huống\"}")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID thirdId = UUID.fromString(JsonPath.read(third, "$.id"));
        mvc.perform(post(BASE + "/assessments/" + thirdId + "/cancel").with(as(w.recruiter)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(put(BASE + "/assessments/" + thirdId + "/result").with(as(w.recruiter))
                .contentType(MediaType.APPLICATION_JSON).content("{\"result\":\"INCONCLUSIVE\"}"))
                .andExpect(status().isConflict());

        mvc.perform(get(path).with(as(w.recruiter))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(3)));
        TestUser scoped = w.user("scoped", "ORG_UNIT", List.of(w.otherUnit.id()), SelectionWorld.ALL);
        mvc.perform(get(path).with(as(scoped))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/assessments/" + id).with(as(scoped))).andExpect(status().isNotFound());
    }

    @Autowired
    vn.yourhrm.recruitment.internal.offer.SelectionJobRunner runner;

    UUID assign(SelectionWorld w, SelectionWorld.App app, Instant due) throws Exception {
        String created = mvc.perform(post(BASE + "/applications/" + app.application() + "/assessments")
                .with(as(w.recruiter)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"assessmentName\":\"Bài test\",\"dueAt\":\"%s\"}".formatted(due)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(created, "$.id"));
    }

    int reminders(SelectionWorld w) {
        return ADMIN.queryForObject("""
                select count(*) from rec.candidate_message where tenant_id = ? and template_code = 'ASSESSMENT_REMINDER'""",
                Integer.class, w.tenant);
    }

    /** D-rec-dev3-08: one reminder per assessment, N hours before the deadline (rec.assessment_reminder_hours). */
    @Test
    void remindsTheCandidateOnceBeforeTheDeadline() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-as2");
        ADMIN.update("""
                insert into rec.candidate_message_template (tenant_id, code, purpose, channel, subject_vi, body_vi)
                values (?, 'ASSESSMENT_REMINDER', 'GENERAL', 'EMAIL', 'Nhắc làm bài',
                        'Chào {{candidateName}}, hạn làm bài là {{dueAt}}.')""", w.tenant);
        SelectionWorld.App app = w.application();
        Instant now = Instant.now();
        UUID later = assign(w, app, now.plus(30, ChronoUnit.HOURS));
        UUID soon = assign(w, app, now.plus(10, ChronoUnit.HOURS));
        TenantContext ctx = new TenantContext(w.tenant, null, "rec-job-it", null, null);

        // default 24 h: only the one due in 10 h is reminded, once
        assertThat(TenantContext.callWith(ctx, () -> service.remind(now))).isEqualTo(1);
        assertThat(TenantContext.callWith(ctx, () -> service.remind(now.plusSeconds(60)))).isZero();
        assertThat(reminders(w)).isEqualTo(1);
        mvc.perform(get(BASE + "/assessments/" + soon).with(as(w.recruiter)))
                .andExpect(jsonPath("$.reminderSentAt").isNotEmpty());
        mvc.perform(get(BASE + "/assessments/" + later).with(as(w.recruiter)))
                .andExpect(jsonPath("$.reminderSentAt").doesNotExist());

        // the frequent job of every tenant reminds the other one when it is 24 h away
        assertThat(runner.runFrequent(now.plus(7, ChronoUnit.HOURS))).isPositive();
        assertThat(reminders(w)).isEqualTo(2);

        // a tenant setting of 0 turns the reminder off; a deadline already passed is never reminded
        ADMIN.update("insert into core.setting_value (tenant_id, setting_key, value) values (?, ?, cast(? as jsonb))",
                w.tenant, "rec.assessment_reminder_hours", "0");
        assign(w, app, now.plus(2, ChronoUnit.HOURS));
        assertThat(TenantContext.callWith(ctx, () -> service.remind(now))).isZero();
        assertThat(reminders(w)).isEqualTo(2);
    }
}
