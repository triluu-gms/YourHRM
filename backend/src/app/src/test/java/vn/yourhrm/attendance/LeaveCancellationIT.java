package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * BR-ATT-066: an approved leave is cancelled or shortened with a reason, by the employee before it starts or by HR at
 * any time; the days go back to the balance, the timesheet follows and a change inside a LOCKED period becomes a retro
 * request for the next close.
 */
class LeaveCancellationIT extends TaPhase2Dev4Base {

    @Test
    void employeeShortensAndCancelsAFutureLeaveAndGetsTheDaysBack() throws Exception {
        World w = world("att-p2-cancel-future");
        annualBalance(w, NEXT_MON, 10);
        int year = NEXT_MON.getYear();
        UUID id = leave(w, w.ess(), """
                {"leaveTypeCode":"ANNUAL","startDate":"%s","endDate":"%s"}""".formatted(NEXT_MON,
                NEXT_MON.plusDays(2)));
        approve(w, id);
        assertThat(balance(w, year)).isEqualByComparingTo("7");

        // a reason is required
        postJson(w.ess(), "/leave-requests/" + id + "/cancel", "{}").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("reason-required"));
        // shorten to Tuesday noon: 1.5 days come back
        postJson(w.ess(), "/leave-requests/" + id + "/shorten", """
                {"newEndDate":"%s","newEndPart":"AM","reason":"Xong việc sớm"}""".formatted(NEXT_MON.plusDays(1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.action").value("SHORTEN"))
                .andExpect(jsonPath("$.refundedDays").value(1.5)).andExpect(jsonPath("$.retro").value(false))
                .andExpect(jsonPath("$.request.endDate").value(NEXT_MON.plusDays(1).toString()))
                .andExpect(jsonPath("$.request.endPart").value("AM"));
        assertThat(balance(w, year)).isEqualByComparingTo("8.5");
        // not shorter
        postJson(w.ess(), "/leave-requests/" + id + "/shorten", """
                {"newEndDate":"%s","newEndPart":"FULL","reason":"x"}""".formatted(NEXT_MON.plusDays(1)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("not-shorter"));
        // the freed Wednesday can be requested again
        UUID other = leave(w, w.ess(), """
                {"leaveTypeCode":"ANNUAL","startDate":"%s"}""".formatted(NEXT_MON.plusDays(2)));
        assertThat(other).isNotNull();

        // cancel: the rest comes back, twice is refused
        postJson(w.ess(), "/leave-requests/" + id + "/cancel", "{\"reason\":\"Hủy kế hoạch\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.request.status").value("CANCELLED"))
                .andExpect(jsonPath("$.refundedDays").value(1.5));
        assertThat(balance(w, year)).isEqualByComparingTo("10");
        postJson(w.ess(), "/leave-requests/" + id + "/cancel", "{\"reason\":\"again\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("not-approved"));

        mvc.perform(get(BASE + "/leave-requests/" + id + "/cancellations").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].action").value("SHORTEN")).andExpect(jsonPath("$[0].actorRole")
                        .value("EMPLOYEE"))
                .andExpect(jsonPath("$[1].action").value("CANCEL"));
        assertThat(ADMIN.queryForList("""
                select payload ->> 'status' from att.outbox_event where tenant_id = ?
                   and event_type = 'att.AbsenceChanged' order by created_at, id""", String.class, w.tenant()))
                .containsExactly("APPROVED", "SHORTENED", "CANCELLED");
    }

    @Test
    void aStartedLeaveIsChangedByHrOnlyAndTheTimesheetFollows() throws Exception {
        World w = world("att-p2-cancel-started");
        annualBalance(w, MON, 10);
        UUID id = leave(w, w.ess(), """
                {"leaveTypeCode":"ANNUAL","startDate":"%s","endDate":"%s"}""".formatted(MON, MON.plusDays(2)));
        approve(w, id);
        assertThat(code(w, MON.plusDays(2))).isEqualTo("P");

        postJson(w.ess(), "/leave-requests/" + id + "/cancel", "{\"reason\":\"x\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("leave-started"));
        // HR shortens it to Monday: Tuesday and Wednesday are recomputed without leave (absent, no punches)
        postJson(w.admin(), "/leave-requests/" + id + "/shorten", """
                {"newEndDate":"%s","reason":"Đi làm lại sớm"}""".formatted(MON))
                .andExpect(status().isOk()).andExpect(jsonPath("$.refundedDays").value(2));
        assertThat(code(w, MON)).isEqualTo("P");
        assertThat(code(w, MON.plusDays(2))).isNotEqualTo("P");
        assertThat(ADMIN.queryForObject("""
                select actor_role from att.leave_cancellation where leave_request_id = ?""", String.class, id))
                .isEqualTo("HR");
    }

    @Test
    void aChangeInALockedPeriodBecomesARetroRequestAndAClosedOneIsRefused() throws Exception {
        World w = world("att-p2-cancel-retro");
        annualBalance(w, MON, 10);
        calendar(w);
        UUID p1 = period(w, P1_START);
        UUID first = leave(w, w.admin(), """
                {"leaveTypeCode":"ANNUAL","startDate":"%s","endDate":"%s"}""".formatted(MON, MON.plusDays(1)));
        approve(w, first);
        UUID second = leave(w, w.admin(), """
                {"leaveTypeCode":"ANNUAL","startDate":"%s"}""".formatted(MON.plusDays(3)));
        approve(w, second);
        recompute(w, w.e(), P1_START, P1_END);

        // CLOSED, not locked: reopen first
        close(w, p1, WAIVE_ALL).andExpect(status().isCreated());
        postJson(w.admin(), "/leave-requests/" + second + "/cancel", "{\"reason\":\"sai ngày\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("period-closed"));
        postJson(w.admin(), "/attendance-periods/" + p1 + "/reopen", "{\"reason\":\"x\"}").andExpect(status().isOk());

        lock(w, p1);
        assertThat(periodStatus(p1)).isEqualTo("LOCKED");
        Integer calcBefore = ADMIN.queryForObject("""
                select calc_version from att.daily_timesheet where employment_id = ? and work_date = ?""",
                Integer.class, w.e(), MON.plusDays(3));
        postJson(w.admin(), "/leave-requests/" + second + "/cancel", "{\"reason\":\"Nhân viên đi làm\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.retro").value(true))
                .andExpect(jsonPath("$.refundedDays").value(1));
        // the locked day is not rewritten; a retro request waits for the next close
        assertThat(ADMIN.queryForObject("""
                select calc_version from att.daily_timesheet where employment_id = ? and work_date = ?""",
                Integer.class, w.e(), MON.plusDays(3))).isEqualTo(calcBefore);
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.retro_request where employment_id = ? and period_id = ?
                   and status = 'PENDING'""", Integer.class, w.e(), p1)).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select (payload ->> 'retro')::boolean from att.outbox_event where tenant_id = ?
                   and event_type = 'att.AbsenceChanged' and payload ->> 'status' = 'CANCELLED'""",
                Boolean.class, w.tenant())).isTrue();
    }

    String code(World w, java.time.LocalDate d) {
        return ADMIN.queryForObject("""
                select primary_code from att.daily_timesheet where employment_id = ? and work_date = ?""",
                String.class, w.e(), d);
    }
}
