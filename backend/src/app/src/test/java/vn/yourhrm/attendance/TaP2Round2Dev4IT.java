package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import vn.yourhrm.attendance.internal.application.signoff.SignoffCatalogues;
import vn.yourhrm.attendance.internal.application.signoff.TimesheetConfirmationService;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * T&amp;A phase 2 round 2, Dev4:
 * <ul>
 *   <li>D-ta-dev4-01: the employee's own cancel / shorten tells the line manager (People reporting line, else the
 *       approver); HR's cancel tells the employee;</li>
 *   <li>D-ta-dev4-08: the confirmation window notice is sent once per period and employee; a recalculation that
 *       changes the confirmed totals asks for a new confirmation (answerable after the window, until the close), one
 *       that changes nothing does not;</li>
 *   <li>D-ta-dev4-09: a recalculation that changes the unit's figures revokes the sign-off and SIGNOFF_MISSING is
 *       back (the open-dispute block is in {@link TimesheetSignoffIT});</li>
 *   <li>D-ta-int-03: the MSS dashboard attaches punches like daily processing (overnight shift) and uses the late
 *       grace of the tolerance policy in force.</li>
 * </ul>
 */
class TaP2Round2Dev4IT extends TaPhase2Dev4Base {

    @Autowired
    TimesheetConfirmationService confirmations;

    @Override
    List<String> extraAdminPermissions() {
        return List.of(AttendancePermissions.TIMESHEET_SIGNOFF, AttendancePermissions.MSS_VIEW,
                AttendancePermissions.POLICY_VIEW, AttendancePermissions.POLICY_UPDATE);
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

    UUID ownerTenant;

    List<String> notices(TestUser to, String eventCode) {
        return ADMIN.queryForList("""
                select title from core.notification where recipient_user_id = ? and event_code = ?
                 order by created_at""", String.class, to.userId(), eventCode);
    }

    // ------------------------------------------------------------------------------------------- D-ta-dev4-01

    @Test
    void cancellingALeaveTellsTheManagerOrTheEmployee() throws Exception {
        World w = world("att-r2-cancel-notice");
        annualBalance(w, NEXT_MON, 10);
        UUID id = leave(w, w.ess(), """
                {"leaveTypeCode":"ANNUAL","startDate":"%s","endDate":"%s"}""".formatted(NEXT_MON,
                NEXT_MON.plusDays(2)));
        approve(w, id);

        // no reporting line in People: the manager who approved the leave is told
        postJson(w.ess(), "/leave-requests/" + id + "/shorten", """
                {"newEndDate":"%s","newEndPart":"FULL","reason":"Xong việc sớm"}""".formatted(NEXT_MON.plusDays(1)))
                .andExpect(status().isOk());
        assertThat(notices(w.manager(), "att.LeaveShortenedByEmployee")).singleElement().asString()
                .contains(w.employeeNo());
        assertThat(notices(w.ess(), "att.LeaveShortenedByEmployee")).isEmpty();

        // with a reporting line, the line manager's user is told (not the approver)
        Employee boss = PPL.employee(w.tenant(), w.le(), w.unit(), "Phạm", "Sếp", HIRE);
        TestUser bossUser = PPL.userWith(w.tenant(), "SELF", List.of(), AttendancePermissions.ESS_VIEW);
        PPL.link(bossUser, boss);
        ADMIN.update("update att.ext_hr_assignment set manager_employment_id = ? where tenant_id = ? "
                + "and employment_id = ?", boss.employmentId(), w.tenant(), w.e());
        postJson(w.ess(), "/leave-requests/" + id + "/cancel", "{\"reason\":\"Hủy kế hoạch\"}")
                .andExpect(status().isOk());
        assertThat(notices(bossUser, "att.LeaveCancelledByEmployee")).hasSize(1);
        assertThat(notices(w.manager(), "att.LeaveCancelledByEmployee")).isEmpty();

        // HR cancels: the employee is told, not the manager
        UUID other = leave(w, w.ess(), """
                {"leaveTypeCode":"ANNUAL","startDate":"%s"}""".formatted(NEXT_MON.plusDays(3)));
        approve(w, other);
        postJson(w.admin(), "/leave-requests/" + other + "/cancel", "{\"reason\":\"Cần người trực\"}")
                .andExpect(status().isOk());
        assertThat(notices(w.ess(), "att.LeaveCancelledByHr")).hasSize(1);
        assertThat(notices(bossUser, "att.LeaveCancelledByEmployee")).hasSize(1);
    }

    // ------------------------------------------------------------------------------------------- D-ta-dev4-08

    @Test
    void theWindowNoticeIsSentOnceAndARecalculationThatChangesTheFiguresAsksForANewConfirmation()
            throws Exception {
        World w = world("att-r2-reconfirm");
        calendar(w);
        UUID p1 = period(w, P1_START);
        recompute(w, w.e(), P1_START, P1_END);

        // not enabled: no notice
        assertThat(call(w, () -> confirmations.notifyOpenWindows(TODAY))).isZero();
        setting(w, SignoffCatalogues.SETTING_CONFIRM_ENABLED, "true");
        setting(w, SignoffCatalogues.SETTING_CONFIRM_WINDOW_DAYS, "0");
        assertThat(call(w, () -> confirmations.notifyOpenWindows(TODAY))).isEqualTo(1);
        assertThat(call(w, () -> confirmations.notifyOpenWindows(TODAY))).isZero();
        assertThat(notices(w.ess(), "att.TimesheetConfirmWindowOpen")).hasSize(1);

        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, "{\"action\":\"CONFIRM\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("CONFIRMED"));
        assertThat(ADMIN.queryForObject("""
                select summary ->> 'days' from att.timesheet_confirmation where period_id = ?""", String.class, p1))
                .isNotNull();

        // a recalculation that leaves the figures as they were changes nothing
        recompute(w, w.e(), P1_START, P1_END);
        assertThat(answer(p1)).isEqualTo("CONFIRMED");

        // the window closes; then punches arrive for Monday and the day is recalculated: days / hours change
        setting(w, SignoffCatalogues.SETTING_CONFIRM_WINDOW_DAYS, "1");
        punch(w, w.e(), MON, "08:00", "IN");
        punch(w, w.e(), MON, "17:00", "OUT");
        recompute(w, w.e(), MON, MON);
        assertThat(answer(p1)).isEqualTo("RECONFIRM_REQUIRED");
        assertThat(notices(w.ess(), "att.TimesheetReconfirmRequired")).hasSize(1);
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/confirmations").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("RECONFIRM_REQUIRED"));

        // still answerable after the window, until the close
        mvc.perform(get(BASE + "/me/timesheet-confirmations").with(as(w.ess()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.periodId == '" + p1 + "')].open").value(true))
                .andExpect(jsonPath("$[?(@.periodId == '" + p1 + "')].answer").value("RECONFIRM_REQUIRED"));
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, "{\"action\":\"CONFIRM\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value("CONFIRMED"));
        // a confirmed answer outside the window is closed again
        postJson(w.ess(), "/me/timesheet-confirmations/" + p1, "{\"action\":\"CONFIRM\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("confirmation-window-closed"));
    }

    String answer(UUID period) {
        return ADMIN.queryForObject("select status from att.timesheet_confirmation where period_id = ?",
                String.class, period);
    }

    // ------------------------------------------------------------------------------------------- D-ta-dev4-09

    @Test
    void aRecalculationThatChangesTheUnitFiguresRevokesTheSignOff() throws Exception {
        World w = world("att-r2-revoke");
        calendar(w);
        UUID p1 = period(w, P1_START);
        recompute(w, w.e(), P1_START, P1_END);
        setting(w, SignoffCatalogues.SETTING_SIGNOFF_REQUIRED, "true");

        String signed = body(postJson(w.manager(), "/attendance-periods/" + p1 + "/signoffs", """
                {"orgUnitId":"%s"}""".formatted(w.unit().id())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SIGNED")));
        String signoffId = JsonPath.read(signed, "$.id");
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/checklist").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[?(@.code == 'SIGNOFF_MISSING')]").isEmpty());

        // unchanged figures: still signed
        recompute(w, w.e(), P1_START, P1_END);
        assertThat(signoff(signoffId)).isEqualTo("SIGNED");

        punch(w, w.e(), MON, "08:00", "IN");
        punch(w, w.e(), MON, "17:00", "OUT");
        recompute(w, w.e(), MON, MON);
        assertThat(signoff(signoffId)).isEqualTo("REVOKED");
        assertThat(ADMIN.queryForObject("select auto_revoked from att.timesheet_signoff where id = ?::uuid",
                Boolean.class, signoffId)).isTrue();
        assertThat(notices(w.manager(), "att.TimesheetSignoffAutoRevoked")).hasSize(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'AUTO_REVOKE_SIGN_OFF'""",
                Long.class, w.tenant())).isEqualTo(1L);
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/signoffs").with(as(w.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.units[0].signoff.status").value("REVOKED"))
                .andExpect(jsonPath("$.units[0].signoff.autoRevoked").value(true));
        // SIGNOFF_MISSING is back on the checklist and blocks the close
        mvc.perform(get(BASE + "/attendance-periods/" + p1 + "/checklist").with(as(w.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.code == 'SIGNOFF_MISSING')].count").value(1));
        close(w, p1, WAIVE_ALL).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.items[?(@.code == 'SIGNOFF_MISSING')].count").value(1));
        // signing again on the new figures lets the period close
        postJson(w.manager(), "/attendance-periods/" + p1 + "/signoffs", """
                {"orgUnitId":"%s"}""".formatted(w.unit().id())).andExpect(status().isOk())
                .andExpect(jsonPath("$.autoRevoked").value(false));
        close(w, p1, WAIVE_ALL).andExpect(status().isCreated());
    }

    String signoff(String id) {
        return ADMIN.queryForObject("select status from att.timesheet_signoff where id = ?::uuid", String.class, id);
    }

    // ------------------------------------------------------------------------------------------- D-ta-int-03

    @Test
    void theDashboardAttachesNightShiftPunchesAndUsesTheTolerancePolicy() throws Exception {
        World w = world("att-r2-mss");
        // a night shift 22:00-06:00 six days a week for a colleague
        postJson(w.admin(), "/shifts", """
                {"code":"DEM","nameVi":"Ca đêm","startTime":"22:00","endTime":"06:00",
                 "breaks":[{"start":"02:00","end":"02:45"}],"graceInMin":5,"graceOutMin":5}""")
                .andExpect(status().isCreated());
        StringBuilder days = new StringBuilder("[");
        for (int i = 0; i < 7; i++) {   // Saturday is the weekly rest day (VN-05); Sunday night is worked
            days.append(i == 0 ? "" : ",").append(i == 5 ? "{\"dayIndex\":5,\"dayKind\":\"REST\"}"
                    : "{\"dayIndex\":%d,\"dayKind\":\"WORK\",\"shiftCode\":\"DEM\"}".formatted(i));
        }
        days.append(']');
        UUID night = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/schedule-patterns", """
                {"code":"DEM7","nameVi":"Đêm","cycleLengthDays":7,"anchorDate":"2020-01-06","days":%s}"""
                .formatted(days)).andExpect(status().isCreated())), "$.pattern.id"));
        Employee nightWorker = PPL.employee(w.tenant(), w.le(), w.unit(), "Lê", "Đêm", HIRE);
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, ?, 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                w.tenant(), nightWorker.employmentId(), nightWorker.personId(), w.le(), HIRE, Ids.newId());
        call(w, () -> {
            projection.apply(new LineVersion(Ids.newId(), nightWorker.assignmentKey(), nightWorker.employmentId(),
                    nightWorker.personId(), "PRIMARY", w.le(), w.unit().id(), null, null, null, null, null, "STAFF",
                    "FULL_TIME", BigDecimal.ONE, HIRE, null), false);
            return null;
        });
        postJson(w.admin(), "/employments/" + nightWorker.employmentId() + "/schedule-assignments", """
                {"assignmentKey":"%s","patternId":"%s","validFrom":"%s"}""".formatted(nightWorker.assignmentKey(),
                night, P1_START.minusMonths(7))).andExpect(status().isCreated());

        // the office employee arrives 8 minutes late (shift grace 5); the night worker leaves Sunday's night shift
        // on Monday 05:58 and comes back for Monday's night shift at 22:20
        punch(w, w.e(), MON, "08:08", "IN");
        punch(w, nightWorker.employmentId(), MON, "05:58", "OUT");
        punch(w, nightWorker.employmentId(), MON, "22:20", "IN");

        String before = body(mvc.perform(get(BASE + "/mss/dashboard").param("date", MON.toString())
                .with(as(w.manager()))).andExpect(status().isOk()));
        assertThat(statusOf(before, w.e())).isEqualTo("LATE");
        // Monday's 05:58 belongs to Sunday's shift: Monday's first punch is 22:20, late
        assertThat(statusOf(before, nightWorker.employmentId())).isEqualTo("LATE");
        assertThat((List<String>) JsonPath.read(before, "$.members[?(@.employmentId == '"
                + nightWorker.employmentId() + "')].firstIn")).containsExactly("22:20:00");

        // a tolerance policy of the legal entity: 10 minutes late grace
        UUID set = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/policy-sets", """
                {"policyKind":"TOLERANCE","code":"G10","nameVi":"G10","rules":
                 {"late":{"graceMin":10,"mode":"MINUTES","deductGrace":false},"early":{"graceMin":5}}}""")
                .andExpect(status().isCreated())), "$.id"));
        postJson(w.admin(), "/policy-assignments", """
                {"policyKind":"TOLERANCE","policySetId":"%s","targetType":"LEGAL_ENTITY","legalEntityId":"%s",
                 "validFrom":"%s"}""".formatted(set, w.le(), P1_START)).andExpect(status().isCreated());
        String after = body(mvc.perform(get(BASE + "/mss/dashboard").param("date", MON.toString())
                .with(as(w.manager()))).andExpect(status().isOk()));
        assertThat(statusOf(after, w.e())).isEqualTo("PRESENT");
        assertThat(statusOf(after, nightWorker.employmentId())).isEqualTo("LATE");
    }

    static String statusOf(String json, UUID employmentId) {
        List<String> s = JsonPath.read(json, "$.members[?(@.employmentId == '" + employmentId + "')].status");
        assertThat(s).hasSize(1);
        return s.getFirst();
    }
}
