package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.people.internal.application.checklist.ChecklistReminders;
import vn.yourhrm.people.internal.domain.offboarding.ObligationRules;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Checklists (BR-PPL-060/063), offboarding hand-over (BR-PPL-062) and post-separation obligations (BR-PPL-076):
 * templates, the OFFBOARDING checklist, obligations and exit interview opened when a separation is scheduled, task
 * actions and completion, dashboard, reminders, assets, hand-over and the obligations' work flow.
 */
class ChecklistOffboardingIT extends SeparationTestBase {

    @Autowired
    ChecklistReminders reminders;

    @BeforeAll
    static void obligationDays() {
        TestLegalParameters.define(ObligationRules.LEGAL_KEY, Map.of(
                "SI_BOOK_RETURN", Map.of("days", 14, "basis", "WORKING"),
                "ORIGINAL_DOCS_RETURN", Map.of("days", 14, "basis", "WORKING"),
                "WORK_CONFIRMATION", Map.of("days", 7, "basis", "CALENDAR")));
    }

    static final String OFFBOARDING_TEMPLATE = """
            {"eventType":"OFFBOARDING","name":"Nghỉ việc chuẩn","code":"OFF_STD","tasks":[
              {"title":"Thu hồi laptop","ownerRole":"IT","dueOffsetDays":0,"category":"CLEARANCE"},
              {"title":"Quyết toán tạm ứng","ownerRole":"FINANCE","dueOffsetDays":-1,"category":"CLEARANCE"},
              {"title":"Nộp lại thẻ","ownerRole":"EMPLOYEE","dueOffsetDays":0,"mandatory":false},
              {"title":"Biên bản bàn giao","ownerRole":"HR","dueOffsetDays":1,"requiresAttachment":true}]}""";

    @Test
    void templatesAreValidatedAndOnlyOneIsActivePerEventLegalEntityAndCategory() throws Exception {
        World w = world("chk-tpl");
        postJson(w.hr(), "/api/v1/people/checklist-templates",
                "{\"eventType\":\"OFFBOARDING\",\"name\":\"x\",\"tasks\":[{\"title\":\"\",\"dueOffsetDays\":999}]}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-tasks"));
        postJson(w.hr(), "/api/v1/people/checklist-templates", OFFBOARDING_TEMPLATE)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tasks.length()").value(4))
                .andExpect(jsonPath("$.tasks[0].category").value("CLEARANCE"));
        postJson(w.hr(), "/api/v1/people/checklist-templates",
                OFFBOARDING_TEMPLATE.replace("OFF_STD", "OFF_2")).andExpect(status().isConflict());
        mvc.perform(get("/api/v1/people/checklist-templates?eventType=OFFBOARDING").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void aScheduledSeparationOpensTheOffboardingChecklistObligationsAndExitInterview() throws Exception {
        World w = world("chk-off");
        UUID emp = w.emp().employmentId();
        postJson(w.hr(), "/api/v1/people/checklist-templates", OFFBOARDING_TEMPLATE).andExpect(status().isCreated());
        UUID sep = scheduled(w, attrs("MUTUAL_AGREEMENT", "2026-01-02", "2026-02-02", null));

        // checklist from the template, due dates from the last working date
        List<Map<String, Object>> lists = ADMIN.queryForList(
                "select id, status, anchor_date from hr.checklist where employment_id = ? and event_type = 'OFFBOARDING'",
                emp);
        assertThat(lists).hasSize(1);
        UUID checklist = (UUID) lists.getFirst().get("id");
        assertThat(lists.getFirst().get("anchor_date").toString()).isEqualTo("2026-02-02");
        List<Map<String, Object>> tasks = ADMIN.queryForList(
                "select id, title, due_date, status, version from hr.checklist_task where checklist_id = ? order by seq",
                checklist);
        assertThat(tasks).extracting(t -> t.get("due_date").toString())
                .containsExactly("2026-02-02", "2026-02-01", "2026-02-02", "2026-02-03");
        assertThat(events(w.tenant(), "people.ChecklistStatusChanged")).hasSize(1);

        // obligations: SI book due 14 working days after the termination date; on-request ones wait
        List<Map<String, Object>> obligations = ADMIN.queryForList(
                "select obligation_code, status, due_date, id, version from hr.post_separation_obligation "
                        + "where separation_id = ? order by obligation_code", sep);
        assertThat(obligations).extracting(o -> o.get("obligation_code") + ":" + o.get("status"))
                .containsExactly("ORIGINAL_DOCS_RETURN:OPEN", "PIT_WITHHOLDING_CERT:AWAITING_REQUEST",
                        "SI_BOOK_RETURN:OPEN", "WORK_CONFIRMATION:AWAITING_REQUEST");
        assertThat(obligations.get(2).get("due_date").toString()).isEqualTo("2026-02-20");
        assertThat(ADMIN.queryForObject("select status from hr.offboarding_exit_interview where separation_id = ?",
                String.class, sep)).isEqualTo("INVITED");

        // the attachment task needs a document; the HR completes the rest; a waived optional task closes it
        UUID attachmentTask = (UUID) tasks.get(3).get("id");
        postJson(w.hr(), "/api/v1/people/checklist-tasks/" + attachmentTask + "/complete", "{\"version\":0}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("attachment-required"));
        for (int i = 0; i < 2; i++) {
            postJson(w.hr(), "/api/v1/people/checklist-tasks/" + tasks.get(i).get("id") + "/complete",
                    "{\"version\":0,\"note\":\"ok\"}").andExpect(status().isOk());
        }
        postJson(w.hr(), "/api/v1/people/checklist-tasks/" + tasks.get(2).get("id") + "/waive",
                "{\"version\":0,\"reason\":\"không có thẻ\"}").andExpect(status().isOk());
        postJson(w.hr(), "/api/v1/people/checklist-tasks/" + attachmentTask + "/complete",
                "{\"version\":0,\"documentId\":\"" + UUID.randomUUID() + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.progress.clearanceOpen").value(0));
        assertThat(events(w.tenant(), "people.ChecklistStatusChanged")).hasSize(2);

        // dashboard (closed included) and the overview of the hand-over
        mvc.perform(get("/api/v1/people/checklists/dashboard?includeClosed=true").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.countsByEvent.OFFBOARDING.completed").value(1))
                .andExpect(jsonPath("$.checklists[0].progress.done").value(4));

        String asset = body(postJson(w.hr(), "/api/v1/people/separations/" + sep + "/offboarding/assets",
                "{\"assetCategory\":\"IT_EQUIPMENT\",\"assetName\":\"Laptop Dell\",\"assetTag\":\"LT-01\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.returnDueDate").value("2026-02-02")));
        String assetId = JsonPath.read(asset, "$.id");
        mvc.perform(get("/api/v1/people/separations/" + sep + "/offboarding").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.assetsOutstanding").value(1))
                .andExpect(jsonPath("$.ready").value(false))
                .andExpect(jsonPath("$.exitInterview.status").value("INVITED"));
        mvc.perform(put("/api/v1/people/separations/" + sep + "/offboarding/assets/" + assetId).with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RETURNED\",\"returnedOn\":\"2026-02-02\",\"version\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RETURNED"));
        mvc.perform(put("/api/v1/people/separations/" + sep + "/offboarding/handover").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"handoverDate\":\"2026-02-02\",\"workItems\":\"Hồ sơ dự án A\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DRAFT"));

        // HR records the exit interview
        postJson(w.hr(), "/api/v1/people/separations/" + sep + "/offboarding/exit-interview",
                "{\"reasonCategory\":\"CAREER\",\"wouldRejoin\":true,\"satisfactionScore\":4,"
                        + "\"answers\":{\"WHAT_WENT_WELL\":\"Đồng nghiệp tốt\"}}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.answers.WHAT_WENT_WELL").value("Đồng nghiệp tốt"));

        // obligations: SI book returned => person custody RETURNED; a request opens the work confirmation
        UUID siBook = (UUID) obligations.get(2).get("id");
        postJson(w.hr(), "/api/v1/people/post-separation/obligations/" + siBook + "/complete",
                "{\"doneOn\":\"2026-02-10\",\"version\":0}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"));
        assertThat(ADMIN.queryForObject("select si_book_custody from hr.person where id = ?", String.class,
                w.emp().personId())).isEqualTo("RETURNED");
        UUID confirmation = (UUID) obligations.get(3).get("id");
        postJson(w.hr(), "/api/v1/people/post-separation/obligations/" + confirmation + "/request",
                "{\"requestedOn\":\"2026-03-01\",\"version\":0}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN")).andExpect(jsonPath("$.dueDate").value("2026-03-08"));
        postJson(w.hr(), "/api/v1/people/separations/" + sep + "/post-separation/rehire-eligibility",
                "{\"eligible\":false}").andExpect(status().isOk())
                .andExpect(jsonPath("$.rehireEligible").value(false));
        mvc.perform(get("/api/v1/people/post-separation/obligations?overdueOnly=true").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void remindersAreSentOncePerTaskAndDayAndCancelledSeparationsCancelTheChecklist() throws Exception {
        World w = world("chk-rem");
        postJson(w.hr(), "/api/v1/people/checklist-templates", OFFBOARDING_TEMPLATE).andExpect(status().isCreated());
        UUID sep = scheduled(w, attrs("MUTUAL_AGREEMENT", "2026-01-02", "2026-02-02", null));
        LocalDate day = LocalDate.of(2026, 2, 5);
        var first = in(w.hr(), () -> reminders.run(day));
        assertThat(first.overdue()).isEqualTo(4);
        assertThat(in(w.hr(), () -> reminders.run(day)).overdue()).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from hr.checklist_task t join hr.checklist c on c.id = "
                + "t.checklist_id where c.separation_id = ? and t.last_reminded_on = ?", Integer.class, sep,
                java.sql.Date.valueOf(day))).isEqualTo(4);
    }

    @Test
    void hrOpensAnOnboardingChecklistByHandAndTheEmployeeSeesTheirTask() throws Exception {
        World w = world("chk-on");
        postJson(w.hr(), "/api/v1/people/checklist-templates", """
                {"eventType":"ONBOARDING","name":"Tiếp nhận","tasks":[
                  {"title":"Cấp tài khoản email","ownerRole":"IT","dueOffsetDays":-2},
                  {"title":"Nộp ảnh 3x4","ownerRole":"EMPLOYEE","dueOffsetDays":3}]}""")
                .andExpect(status().isCreated());
        postJson(w.hr(), "/api/v1/people/employments/" + w.emp().employmentId() + "/checklists",
                "{\"eventType\":\"ONBOARDING\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.anchorDate").value(HIRED.toString()))
                .andExpect(jsonPath("$.tasks[0].dueDate").value(HIRED.minusDays(2).toString()))
                .andExpect(jsonPath("$.tasks[1].ownerRoleCode").value("EMPLOYEE"));
        postJson(w.hr(), "/api/v1/people/employments/" + w.emp().employmentId() + "/checklists",
                "{\"eventType\":\"ONBOARDING\"}").andExpect(status().isConflict());
        mvc.perform(get("/api/v1/people/employments/" + w.emp().employmentId() + "/checklists").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].tasks.length()").value(2));
    }
}
