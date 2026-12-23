package vn.yourhrm.recruitment.selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Interview scheduling end to end (BR-REC-033..035, 039; P13): panel of active employees, calendar stub with video
 * link, reschedule history, cancel / no-show / held, panel answers and "my interviews", data scope, free slots.
 */
class InterviewIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";

    ResultActions postJson(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    /** 10:00 local time on the next Tuesday at least a week ahead. */
    static Instant slot(int extraDays) {
        LocalDate d = LocalDate.now().plusWeeks(1).with(TemporalAdjusters.next(DayOfWeek.TUESDAY))
                .plusDays(extraDays);
        return d.atTime(10, 0).atZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).toInstant();
    }

    String schedule(SelectionWorld w, TestUser by, UUID app, Instant start, TestUser... panel) throws Exception {
        StringBuilder p = new StringBuilder();
        for (int i = 0; i < panel.length; i++) {
            p.append(i == 0 ? "" : ",").append("{\"userAccountId\":\"").append(panel[i].userId())
                    .append("\",\"panelRole\":\"").append(i == 0 ? "LEAD" : "INTERVIEWER").append("\"}");
        }
        return body(postJson(by, "/applications/" + app + "/interviews", """
                {"interviewType":"VIDEO","startAt":"%s","durationMinutes":60,"panel":[%s]}"""
                .formatted(start, p)).andExpect(status().isCreated()));
    }

    @Test
    void schedulesWithAPanelOfActiveEmployeesAndNotifiesThem() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-int1");
        TestUser a = w.employee("a", RecruitmentPermissions.SCORECARD_SUBMIT);
        TestUser b = w.employee("b");
        SelectionWorld.App app = w.application();

        String json = schedule(w, w.recruiter, app.application(), slot(0), a, b);
        UUID id = UUID.fromString(JsonPath.read(json, "$.interview.id"));
        assertThat((String) JsonPath.read(json, "$.interview.status")).isEqualTo("SCHEDULED");
        assertThat((Integer) JsonPath.read(json, "$.interview.roundNo")).isEqualTo(1);
        assertThat((String) JsonPath.read(json, "$.interview.meetingUrl")).startsWith("https://meet.invalid/rec/");
        assertThat((List<?>) JsonPath.read(json, "$.interview.panel")).hasSize(2);
        assertThat((String) JsonPath.read(json, "$.interview.panel[0].displayName")).isEqualTo("Nhân viên a");
        // scorecards due 24 h after the end by default (BR-REC-037)
        assertThat(Instant.parse(JsonPath.read(json, "$.interview.scorecardDueAt")))
                .isEqualTo(slot(0).plus(25, ChronoUnit.HOURS));
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and event_code = 'rec.InterviewScheduled'
                   and source_ref_id = ?""", Integer.class, w.tenant, id)).isEqualTo(2);

        // a user who is not an active employee cannot sit on a panel (BR-REC-039)
        TestUser notEmployee = FIX.user(w.tenant, "x-" + w.suffix() + "@test.local");
        postJson(w.recruiter, "/applications/" + app.application() + "/interviews", """
                {"interviewType":"ONSITE","startAt":"%s","panel":[{"userAccountId":"%s"}]}"""
                .formatted(slot(1), notEmployee.userId()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("panelist-not-active-employee"));

        // a second interview at the same time warns that the panelist is busy
        SelectionWorld.App other = w.application();
        String second = schedule(w, w.recruiter, other.application(), slot(0).plus(30, ChronoUnit.MINUTES), b);
        assertThat((List<String>) JsonPath.read(second, "$.warnings[*].code")).contains("panel-busy");

        // the panelist answers and sees it under "my interviews" (P13)
        mvc.perform(post(BASE + "/interviews/" + id + "/response").with(as(a)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"response\":\"ACCEPTED\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.panel[0].responseStatus").value("ACCEPTED"));
        mvc.perform(get(BASE + "/my/interviews").with(as(a))).andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].id").value(id.toString()));
        mvc.perform(get(BASE + "/my/interviews/" + id).with(as(a))).andExpect(status().isOk());
        // b is not on the panel of nobody else's interview: an outsider gets 404
        TestUser outsider = w.employee("o", RecruitmentPermissions.SCORECARD_SUBMIT);
        mvc.perform(get(BASE + "/my/interviews/" + id).with(as(outsider))).andExpect(status().isNotFound());
    }

    @Test
    void reschedulesWithHistoryCancelsAndRecordsTheOutcome() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-int2");
        TestUser a = w.employee("a");
        SelectionWorld.App app = w.application();
        UUID first = UUID.fromString(JsonPath.read(schedule(w, w.recruiter, app.application(), slot(0), a),
                "$.interview.id"));

        String moved = body(postJson(w.recruiter, "/interviews/" + first + "/reschedule",
                "{\"startAt\":\"%s\",\"durationMinutes\":45}".formatted(slot(1))).andExpect(status().isOk()));
        UUID second = UUID.fromString(JsonPath.read(moved, "$.interview.id"));
        assertThat((String) JsonPath.read(moved, "$.interview.rescheduledFromId")).isEqualTo(first.toString());
        assertThat((List<?>) JsonPath.read(moved, "$.interview.panel")).hasSize(1);
        assertThat(ADMIN.queryForObject("select status from rec.interview where id = ?", String.class, first))
                .isEqualTo("RESCHEDULED");
        mvc.perform(get(BASE + "/interviews/" + first + "/history").with(as(w.recruiter))).andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2))).andExpect(jsonPath("$[0].id").value(first.toString()))
                .andExpect(jsonPath("$[1].id").value(second.toString()));

        // not started yet: neither held nor no-show
        mvc.perform(post(BASE + "/interviews/" + second + "/no-show").with(as(w.recruiter)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("interview-not-started"));
        ADMIN.update("""
                update rec.interview set scheduled_start_at = now() - interval '2 hours',
                       scheduled_end_at = now() - interval '1 hour' where id = ?""", second);
        mvc.perform(post(BASE + "/interviews/" + second + "/no-show").with(as(w.recruiter))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"party\":\"CANDIDATE\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NO_SHOW"))
                .andExpect(jsonPath("$.cancelReasonCode").value("NO_SHOW_CANDIDATE"));

        // a new round: cancel needs a reason
        UUID third = UUID.fromString(JsonPath.read(schedule(w, w.recruiter, app.application(), slot(2), a),
                "$.interview.id"));
        postJson(w.recruiter, "/interviews/" + third + "/cancel", "{}").andExpect(status().isUnprocessableEntity());
        postJson(w.recruiter, "/interviews/" + third + "/cancel", "{\"reasonCode\":\"candidate_request\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelReasonCode").value("CANDIDATE_REQUEST"));
        postJson(w.recruiter, "/interviews/" + third + "/reschedule", "{\"startAt\":\"%s\"}".formatted(slot(3)))
                .andExpect(status().isConflict());

        // a fourth one is held
        UUID fourth = UUID.fromString(JsonPath.read(schedule(w, w.recruiter, app.application(), slot(4), a),
                "$.interview.id"));
        ADMIN.update("update rec.interview set scheduled_start_at = now() - interval '1 hour', "
                + "scheduled_end_at = now() where id = ?", fourth);
        mvc.perform(post(BASE + "/interviews/" + fourth + "/complete").with(as(w.recruiter)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.completedAt").exists());
        mvc.perform(get(BASE + "/applications/" + app.application() + "/interviews").with(as(w.recruiter)))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(4)));
    }

    /** D-rec-dev3-06: without a day start / end, slots follow the tenant's rec.interview_working_hours. */
    @Test
    void freeSlotsFollowTheTenantWorkingHours() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-int4");
        TestUser a = w.employee("a");
        SelectionWorld.App app = w.application();
        LocalDate day = LocalDate.ofInstant(slot(0), java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
        String request = """
                {"panelUserIds":["%s"],"from":"%s","to":"%s","durationMinutes":60}""".formatted(a.userId(), day, day);
        // default 08:00-17:30: 08:00 .. 16:30 every 30 minutes
        List<String> starts = JsonPath.read(body(postJson(w.recruiter, "/applications/" + app.application()
                + "/interview-slots", request).andExpect(status().isOk())), "$[*].start");
        assertThat(starts).hasSize(18).first().isEqualTo(local(day, 8, 0));
        assertThat(starts).last().isEqualTo(local(day, 16, 30));

        ADMIN.update("insert into core.setting_value (tenant_id, setting_key, value) values (?, ?, cast(? as jsonb))",
                w.tenant, "rec.interview_working_hours", "{\"start\":\"13:00\",\"end\":\"15:00\"}");
        starts = JsonPath.read(body(postJson(w.recruiter, "/applications/" + app.application() + "/interview-slots",
                request).andExpect(status().isOk())), "$[*].start");
        assertThat(starts).containsExactly(local(day, 13, 0), local(day, 13, 30), local(day, 14, 0));
    }

    static String local(LocalDate day, int h, int m) {
        return day.atTime(h, m).atZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).toInstant().toString();
    }

    @Test
    void proposedSlotsFreeBusyAndDataScope() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-int3");
        TestUser a = w.employee("a");
        SelectionWorld.App app = w.application();
        SelectionWorld.App other = w.application(w.otherUnit, 1, null, "1990-01-01");
        // a is busy at 10:00 on the first day
        schedule(w, w.recruiter, other.application(), slot(0), a);

        LocalDate day = LocalDate.ofInstant(slot(0), java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
        String slots = body(postJson(w.recruiter, "/applications/" + app.application() + "/interview-slots", """
                {"panelUserIds":["%s"],"from":"%s","to":"%s","durationMinutes":60,"dayStart":"09:00",
                 "dayEnd":"12:00"}""".formatted(a.userId(), day, day)).andExpect(status().isOk()));
        // 09:00, 09:30 would overlap 10:00-11:00 only for 09:30; free: 09:00 and 11:00
        List<String> starts = JsonPath.read(slots, "$[*].start");
        assertThat(starts).containsExactly(day.atTime(9, 0).atZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh"))
                .toInstant().toString(), day.atTime(11, 0).atZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh"))
                .toInstant().toString());

        // a PROPOSED interview with slots; the candidate's pick schedules it
        String proposed = body(postJson(w.recruiter, "/applications/" + app.application() + "/interviews", """
                {"interviewType":"PHONE","panel":[{"userAccountId":"%s"}],
                 "proposedSlots":[{"start":"%s","end":"%s"},{"start":"%s","end":"%s"}]}"""
                .formatted(a.userId(), slot(1), slot(1).plusSeconds(3600), slot(2), slot(2).plusSeconds(3600)))
                .andExpect(status().isCreated()));
        UUID id = UUID.fromString(JsonPath.read(proposed, "$.interview.id"));
        assertThat((String) JsonPath.read(proposed, "$.interview.status")).isEqualTo("PROPOSED");
        assertThat((List<?>) JsonPath.read(proposed, "$.interview.proposedSlots")).hasSize(2);
        postJson(w.recruiter, "/interviews/" + id + "/select-slot", "{\"start\":\"%s\"}".formatted(slot(3)))
                .andExpect(status().isUnprocessableEntity());
        postJson(w.recruiter, "/interviews/" + id + "/select-slot", "{\"start\":\"%s\"}".formatted(slot(2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.interview.id").value(id.toString()))
                .andExpect(jsonPath("$.interview.status").value("SCHEDULED"))
                .andExpect(jsonPath("$.interview.scheduledStartAt").value(slot(2).toString()));
        mvc.perform(put(BASE + "/interviews/" + id + "/proposed-slots").with(as(w.recruiter))
                .contentType(MediaType.APPLICATION_JSON).content("{\"slots\":[]}")).andExpect(status().isConflict());

        // a recruiter scoped to the other unit sees neither the application nor the interview
        TestUser scoped = w.user("scoped", "ORG_UNIT", List.of(w.otherUnit.id()), SelectionWorld.ALL);
        mvc.perform(get(BASE + "/applications/" + app.application() + "/interviews").with(as(scoped)))
                .andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/interviews/" + id).with(as(scoped))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/applications/" + other.application() + "/interviews").with(as(scoped)))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
        // no permission at all: 403
        TestUser none = w.employee("n");
        mvc.perform(get(BASE + "/applications/" + app.application() + "/interviews").with(as(none)))
                .andExpect(status().isForbidden());
    }
}
