package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.signoff.SignoffBaselineBackfill;
import vn.yourhrm.attendance.internal.application.signoff.SignoffCatalogues;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * T&amp;A phase 2 round 3, Dev4 (decisions D-ta-r2-dev4-02 / 03 / 04 / 05 / 08):
 * <ul>
 *   <li>02: a comment-only dispute blocks the sign-off (409 open-disputes) until HR closes it with a reason (audit,
 *       notice); a new answer reopens it; a dispute with correction requests cannot be closed this way;</li>
 *   <li>03: once the correction requests of a dispute are all decided (the last one may be a rejection) and the
 *       figures changed, the DISPUTED answer becomes RECONFIRM_REQUIRED and the employee is told; unchanged figures
 *       leave it DISPUTED;</li>
 *   <li>04: RECONFIRM_PENDING on the close checklist, a warning (not blocking), waivable with the reason;</li>
 *   <li>05: the backfill stores the current figures as the baseline of answers / sign-offs without one, exactly as
 *       answering / signing does, once (a re-run writes nothing); afterwards a recalculation follows them;</li>
 *   <li>08: the MSS dashboard flags a late return after the gap of a SPLIT shift (rule details in
 *       {@code MssSplitLateReturnTest}).</li>
 * </ul>
 */
class TaP2Round3Dev4IT extends TaPhase2Dev4Base {

    @Autowired
    SignoffBaselineBackfill backfill;

    @Override
    List<String> extraAdminPermissions() {
        return List.of(AttendancePermissions.TIMESHEET_SIGNOFF, AttendancePermissions.TIMESHEET_DISPUTE_CLOSE,
                AttendancePermissions.MSS_VIEW);
    }

    @Override
    List<String> extraEssPermissions() {
        return List.of(AttendancePermissions.TIMESHEET_CONFIRM);
    }

    @Override
    List<String> extraManagerPermissions() {
        return List.of(AttendancePermissions.TIMESHEET_SIGNOFF, AttendancePermissions.MSS_VIEW);
    }

    TestUser owner;
    UUID ownerTenant;

    void setting(World w, String key, String value) throws Exception {
        if (owner == null || !w.tenant().equals(ownerTenant)) {
            owner = FIX.owner(w.tenant());
            ownerTenant = w.tenant();
        }
        mvc.perform(put("/api/v1/core/settings/" + key).with(as(owner))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"level":"LEGAL_ENTITY","legalEntityId":"%s","value":%s,"validFrom":"2020-01-01"}"""
                        .formatted(w.le(), value))).andExpect(status().isOk());
    }

    UUID confirmable(World w) throws Exception {
        calendar(w);
        UUID p1 = period(w, P1_START);
        recompute(w, w.e(), P1_START, P1_END);
        setting(w, SignoffCatalogues.SETTING_CONFIRM_ENABLED, "true");
        setting(w, SignoffCatalogues.SETTING_CONFIRM_WINDOW_DAYS, "0");
        return p1;
    }

    List<String> notices(TestUser to, String eventCode) {
        return ADMIN.queryForList("""
                select title from core.notification where recipient_user_id = ? and event_code = ?
                 order by created_at""", String.class, to.userId(), eventCode);
    }

    String answer(UUID period) {
        return ADMIN.queryForObject("select status from att.timesheet_confirmation where period_id = ?",
                String.class, period);
    }

    UUID confirmationId(UUID period) {
        return ADMIN.queryForObject("select id from att.timesheet_confirmation where period_id = ?", UUID.class,
                period);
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

    String missingPunch(java.time.LocalDate d) {
        return """
                {"workDate":"%s","correctionType":"MISSING_PUNCH","requestedIn":"%s","requestedOut":"%s"}"""
                .formatted(d, d.atTime(8, 0).atZone(VN).toInstant(), d.atTime(17, 0).atZone(VN).toInstant());
    }

    // ------------------------------------------------------------------------------------------- D-ta-r2-dev4-02

    @Test
    void aCommentOnlyDisputeBlocksTheSignOffUntilHrClosesIt() throws Exception {
        World w = world("att-r3-dispute-close");
        UUID p1 = confirmable(w);
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, """
                {"action":"DISPUTE","comment":"Tôi nghĩ thiếu một ngày công"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("DISPUTED"))
                .andExpect(jsonPath("$.correctionIds.length()").value(0));
        UUID c = confirmationId(p1);

        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/signoffs").with(as(w.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.units[0].openDisputes").value(1));
        postJson(w.manager(), "/attendance-periods/" + p1 + "/signoffs", """
                {"orgUnitId":"%s"}""".formatted(w.unit().id())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("open-disputes"));

        // the manager has no permission to close it; HR needs a reason
        postJson(w.manager(), "/timesheet-confirmations/" + c + "/close-dispute", "{\"reason\":\"x\"}")
                .andExpect(status().isForbidden());
        postJson(w.admin(), "/timesheet-confirmations/" + c + "/close-dispute", "{\"reason\":\" \"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("reason-required"));
        postJson(w.admin(), "/timesheet-confirmations/" + c + "/close-dispute", """
                {"reason":"Đã đối chiếu máy chấm công: đủ ngày công"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DISPUTED"))
                .andExpect(jsonPath("$.disputeClosedAt").isNotEmpty())
                .andExpect(jsonPath("$.disputeCloseReason").value("Đã đối chiếu máy chấm công: đủ ngày công"));
        postJson(w.admin(), "/timesheet-confirmations/" + c + "/close-dispute", "{\"reason\":\"again\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("dispute-already-closed"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'CLOSE_TIMESHEET_DISPUTE'""",
                Long.class, w.tenant())).isEqualTo(1L);
        assertThat(notices(w.ess(), "att.TimesheetDisputeClosed")).hasSize(1);
        // the employee sees the reason
        mvc.perform(get(BASE + "/me/timesheet-confirmations").with(as(w.ess()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.periodId == '" + p1 + "')].disputeCloseReason")
                        .value("Đã đối chiếu máy chấm công: đủ ngày công"));

        // closed: the sign-off goes through
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/signoffs").with(as(w.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.units[0].openDisputes").value(0));
        postJson(w.manager(), "/attendance-periods/" + p1 + "/signoffs", """
                {"orgUnitId":"%s"}""".formatted(w.unit().id())).andExpect(status().isOk());

        // a new answer of the employee reopens the question
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, """
                {"action":"DISPUTE","comment":"Vẫn thiếu"}""").andExpect(status().isOk())
                .andExpect(jsonPath("$.disputeClosedAt").doesNotExist());
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/signoffs").with(as(w.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.units[0].openDisputes").value(1));

        // a dispute with correction requests is settled by deciding them, not closed
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, """
                {"action":"DISPUTE","comment":"Thiếu thứ Hai","disputes":[%s]}""".formatted(missingPunch(MON)))
                .andExpect(status().isOk());
        postJson(w.admin(), "/timesheet-confirmations/" + c + "/close-dispute", "{\"reason\":\"x\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("dispute-has-corrections"));
        // a confirmed timesheet is no dispute
        decide(w.admin(), ADMIN.queryForObject("select correction_ids[1] from att.timesheet_confirmation "
                + "where period_id = ?", UUID.class, p1), "REJECT");
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, "{\"action\":\"CONFIRM\"}").andExpect(status().isOk());
        postJson(w.admin(), "/timesheet-confirmations/" + c + "/close-dispute", "{\"reason\":\"x\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not-disputed"));
    }

    // ------------------------------------------------------------------------------- D-ta-r2-dev4-03 and 04

    @Test
    void aSettledDisputeWithChangedFiguresAsksForANewConfirmationAndWarnsOnTheChecklist() throws Exception {
        World w = world("att-r3-dispute-settled");
        UUID p1 = confirmable(w);
        // Monday and Tuesday have no punches: the employee disputes both
        String disputed = body(postJson(w.ess(), "/me/timesheet-confirmations/" + p1, """
                {"action":"DISPUTE","comment":"Quên chấm công","disputes":[%s,%s]}"""
                .formatted(missingPunch(MON), missingPunch(MON.plusDays(1))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("DISPUTED")));
        List<String> ids = JsonPath.read(disputed, "$.correctionIds");
        assertThat(ids).hasSize(2);

        // Monday approved: the figures change, but Tuesday is still pending: still a dispute
        decide(w.admin(), UUID.fromString(ids.get(0)), "APPROVE");
        assertThat(answer(p1)).isEqualTo("DISPUTED");
        assertThat(notices(w.ess(), "att.TimesheetDisputeSettledReconfirm")).isEmpty();
        // Tuesday rejected (nothing is recomputed): the last request decided, the figures differ -> confirm again
        decide(w.admin(), UUID.fromString(ids.get(1)), "REJECT");
        assertThat(answer(p1)).isEqualTo("RECONFIRM_REQUIRED");
        assertThat(notices(w.ess(), "att.TimesheetDisputeSettledReconfirm")).hasSize(1);
        mvc.perform(get(BASE + "/me/timesheet-confirmations").with(as(w.ess()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.periodId == '" + p1 + "')].answer").value("RECONFIRM_REQUIRED"))
                .andExpect(jsonPath("$[?(@.periodId == '" + p1 + "')].open").value(true));

        // D-ta-r2-dev4-04: a warning on the checklist
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/checklist").with(as(w.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.code == 'RECONFIRM_PENDING')].count").value(1))
                .andExpect(jsonPath("$.items[?(@.code == 'RECONFIRM_PENDING')].blocking").value(false))
                .andExpect(jsonPath("$.items[?(@.code == 'RECONFIRM_PENDING')].waivable").value(true));

        // confirmed again: the warning is gone
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, "{\"action\":\"CONFIRM\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("CONFIRMED"));
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/checklist").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[?(@.code == 'RECONFIRM_PENDING')]").isEmpty());

        // a dispute whose only request is rejected leaves the figures as they were: it stays DISPUTED
        String again = body(postJson(w.ess(), "/me/timesheet-confirmations/" + p1, """
                {"action":"DISPUTE","comment":"Thứ Tư","disputes":[%s]}""".formatted(missingPunch(MON.plusDays(2))))
                .andExpect(status().isOk()));
        decide(w.admin(), UUID.fromString(JsonPath.<List<String>>read(again, "$.correctionIds").getFirst()),
                "REJECT");
        assertThat(answer(p1)).isEqualTo("DISPUTED");
        assertThat(notices(w.ess(), "att.TimesheetDisputeSettledReconfirm")).hasSize(1);

        // a new recalculation that changes the figures turns the settled dispute into a new confirmation too
        punch(w, w.e(), MON.plusDays(3), "08:00", "IN");
        punch(w, w.e(), MON.plusDays(3), "17:00", "OUT");
        recompute(w, w.e(), MON.plusDays(3), MON.plusDays(3));
        assertThat(answer(p1)).isEqualTo("RECONFIRM_REQUIRED");

        // the warning does not block the close (it is not among the waivers)
        close(w, p1, WAIVE_ALL).andExpect(status().isCreated());
    }

    // ------------------------------------------------------------------------------------------- D-ta-r2-dev4-05

    @Test
    void theBackfillStoresTheBaselineOfOlderAnswersAndSignOffsOnce() throws Exception {
        World w = world("att-r3-backfill");
        UUID p1 = confirmable(w);
        setting(w, SignoffCatalogues.SETTING_SIGNOFF_REQUIRED, "true");
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, "{\"action\":\"CONFIRM\"}")
                .andExpect(status().isOk());
        String signoffId = JsonPath.read(body(postJson(w.manager(), "/attendance-periods/" + p1 + "/signoffs", """
                {"orgUnitId":"%s"}""".formatted(w.unit().id())).andExpect(status().isOk())), "$.id");
        String summary = ADMIN.queryForObject("select summary::text from att.timesheet_confirmation where "
                + "period_id = ?", String.class, p1);
        String hash = ADMIN.queryForObject("select summary_hash from att.timesheet_signoff where id = ?::uuid",
                String.class, signoffId);
        assertThat(summary).isNotNull();
        assertThat(hash).isNotNull();
        // as given before round 2: no baseline
        ADMIN.update("update att.timesheet_confirmation set summary = null where period_id = ?", p1);
        ADMIN.update("update att.timesheet_signoff set summary_hash = null where id = ?::uuid", signoffId);

        // only tenant-wide job runners may start it by hand
        postJson(w.manager(), "/timesheet-signoffs/baseline-backfill", "{}").andExpect(status().isForbidden());
        postJson(w.admin(), "/timesheet-signoffs/baseline-backfill", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmations").value(1)).andExpect(jsonPath("$.signoffs").value(1));
        // the same baseline as answering / signing stores
        assertThat(ADMIN.queryForObject("select summary::text from att.timesheet_confirmation where period_id = ?",
                String.class, p1)).isEqualTo(summary);
        assertThat(ADMIN.queryForObject("select summary_hash from att.timesheet_signoff where id = ?::uuid",
                String.class, signoffId)).isEqualTo(hash);
        // a second run writes nothing (also the nightly job's step)
        SignoffBaselineBackfill.Result again = call(w, () -> backfill.run());
        assertThat(again).isEqualTo(new SignoffBaselineBackfill.Result(0, 0));

        // unchanged figures: nothing happens; changed figures: a new confirmation, the sign-off revoked
        recompute(w, w.e(), P1_START, P1_END);
        assertThat(answer(p1)).isEqualTo("CONFIRMED");
        punch(w, w.e(), MON, "08:00", "IN");
        punch(w, w.e(), MON, "17:00", "OUT");
        recompute(w, w.e(), MON, MON);
        assertThat(answer(p1)).isEqualTo("RECONFIRM_REQUIRED");
        assertThat(ADMIN.queryForObject("select status from att.timesheet_signoff where id = ?::uuid", String.class,
                signoffId)).isEqualTo("REVOKED");
    }

    // ------------------------------------------------------------------------------------------- D-ta-r2-dev4-08

    @Test
    void theDashboardFlagsALateReturnAfterTheGapOfASplitShift() throws Exception {
        World w = world("att-r3-mss-split");
        postJson(w.admin(), "/shifts", """
                {"code":"GAY","nameVi":"Ca gãy","shiftKind":"SPLIT","startTime":"07:00","endTime":"21:00",
                 "breaks":[{"start":"11:00","end":"17:00","splitGap":true}],"graceInMin":5,"graceOutMin":5}""")
                .andExpect(status().isCreated());
        StringBuilder days = new StringBuilder("[");
        for (int i = 0; i < 7; i++) {
            days.append(i == 0 ? "" : ",").append(i == 6 ? "{\"dayIndex\":6,\"dayKind\":\"REST\"}"
                    : "{\"dayIndex\":%d,\"dayKind\":\"WORK\",\"shiftCode\":\"GAY\"}".formatted(i));
        }
        days.append(']');
        UUID pattern = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/schedule-patterns", """
                {"code":"GAY6","nameVi":"Ca gãy","cycleLengthDays":7,"anchorDate":"2020-01-06","days":%s}"""
                .formatted(days)).andExpect(status().isCreated())), "$.pattern.id"));
        Employee late = splitWorker(w, pattern, "Muộn");
        Employee onTime = splitWorker(w, pattern, "Đúng");
        Employee stayed = splitWorker(w, pattern, "Ở lại");
        Employee leftEarly = splitWorker(w, pattern, "Về sớm");
        punch(w, late.employmentId(), MON, "06:58", "IN");
        punch(w, late.employmentId(), MON, "11:00", "OUT");
        punch(w, late.employmentId(), MON, "17:25", "IN");
        punch(w, late.employmentId(), MON, "21:00", "OUT");
        punch(w, onTime.employmentId(), MON, "07:00", "IN");
        punch(w, onTime.employmentId(), MON, "11:01", "OUT");
        punch(w, onTime.employmentId(), MON, "17:04", "IN");
        punch(w, stayed.employmentId(), MON, "07:00", "IN");
        punch(w, stayed.employmentId(), MON, "21:00", "OUT");
        punch(w, leftEarly.employmentId(), MON, "07:00", "IN");
        punch(w, leftEarly.employmentId(), MON, "11:00", "OUT");
        // the office employee (FIXED 08:00, via ShiftKindRules.anchors) is on time
        punch(w, w.e(), MON, "07:59", "IN");

        String json = body(mvc.perform(get(BASE + "/mss/dashboard").param("date", MON.toString())
                .with(as(w.manager()))).andExpect(status().isOk()));
        assertThat(TaP2Round2Dev4IT.statusOf(json, late.employmentId())).isEqualTo("LATE");
        assertThat((List<String>) JsonPath.read(json, "$.members[?(@.employmentId == '" + late.employmentId()
                + "')].lateReturnBlockStart")).containsExactly("17:00:00");
        assertThat((List<String>) JsonPath.read(json, "$.members[?(@.employmentId == '" + late.employmentId()
                + "')].lateReturnAt")).containsExactly("17:25:00");
        assertThat((List<String>) JsonPath.read(json, "$.members[?(@.employmentId == '" + late.employmentId()
                + "')].firstIn")).containsExactly("06:58:00");
        assertThat(TaP2Round2Dev4IT.statusOf(json, onTime.employmentId())).isEqualTo("PRESENT");
        assertThat(TaP2Round2Dev4IT.statusOf(json, stayed.employmentId())).isEqualTo("PRESENT");
        // a past day without a return is absent time of the second block (timesheet), not a late return
        assertThat(TaP2Round2Dev4IT.statusOf(json, leftEarly.employmentId())).isEqualTo("PRESENT");
        assertThat(TaP2Round2Dev4IT.statusOf(json, w.e())).isEqualTo("PRESENT");
        assertThat((List<Object>) JsonPath.read(json, "$.members[?(@.employmentId == '" + onTime.employmentId()
                + "')].lateReturnAt")).allMatch(java.util.Objects::isNull);
    }

    Employee splitWorker(World w, UUID pattern, String given) throws Exception {
        Employee e = PPL.employee(w.tenant(), w.le(), w.unit(), "Ngô", given, HIRE);
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, ?, 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                w.tenant(), e.employmentId(), e.personId(), w.le(), HIRE, Ids.newId());
        call(w, () -> {
            projection.apply(new LineVersion(Ids.newId(), e.assignmentKey(), e.employmentId(), e.personId(),
                    "PRIMARY", w.le(), w.unit().id(), null, null, null, null, null, "STAFF", "FULL_TIME",
                    BigDecimal.ONE, HIRE, null), false);
            return null;
        });
        postJson(w.admin(), "/employments/" + e.employmentId() + "/schedule-assignments", """
                {"assignmentKey":"%s","patternId":"%s","validFrom":"%s"}""".formatted(e.assignmentKey(), pattern,
                P1_START.minusMonths(7))).andExpect(status().isCreated());
        return e;
    }
}
