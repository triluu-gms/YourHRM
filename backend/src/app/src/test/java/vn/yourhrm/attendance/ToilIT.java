package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.attendance.internal.domain.period.ResultLines.Dated;
import vn.yourhrm.attendance.internal.infra.period.AttendanceResultStore;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** Time off in lieu instead of overtime pay: choice, earning, leave, expiry and termination (BR-ATT-050). */
class ToilIT extends PolicyOvertimeP2Support {

    @Autowired
    AttendanceResultStore results;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier(vn.yourhrm.attendance.internal.infra.AttDb.TX)
    org.springframework.transaction.PlatformTransactionManager attTx;

    /** Runs a store read in a T&amp;A transaction of the world's tenant (RLS needs the tenant settings). */
    void inTx(World w, Runnable r) {
        TenantContext.runWith(ctx(w), () -> new org.springframework.transaction.support.TransactionTemplate(attTx)
                .executeWithoutResult(s -> r.run()));
    }

    static final String TOIL_RULES = """
            {"allowed":true,"ratio":2,"expiryMonths":1,"expiryAction":"PAY","terminationAction":"FORFEIT",
             "minutesPerDay":480}""";

    UUID approvedOt(World w, Emp e, LocalDate d, String start, String end, boolean toil) throws Exception {
        UUID id = id(request(w, e.employment(), d.toString(), start, end, PAPER).andExpect(status().isCreated()),
                "$[0].request.id");
        if (toil) {
            putJson(w.admin(), "/overtime-requests/" + id + "/comp-choice", "{\"compChoice\":\"TOIL\"}")
                    .andExpect(status().isOk()).andExpect(jsonPath("$.compChoice").value("TOIL"));
        }
        decide(w.manager(), id, "APPROVE");
        return id;
    }

    static String ledger(Emp e) {
        return ADMIN.queryForList("""
                select txn_type, quantity_min, ot_minutes, coalesce(action, '-') as action from att.toil_ledger
                 where employment_id = ? order by created_at, id""", e.employment()).stream()
                .map(r -> r.get("txn_type") + ":" + r.get("quantity_min") + "/" + r.get("ot_minutes") + "/"
                        + r.get("action"))
                .collect(Collectors.joining(" "));
    }

    @Test
    void overtimeTakenAsTimeOff() throws Exception {
        World w = world("att-toil");
        Emp a = employee(w);
        Emp c = employee(w);
        LocalDate tue = MON.plusDays(1);
        LocalDate wed = MON.plusDays(2);

        // no TOIL policy: the choice is refused
        UUID noPolicy = id(request(w, a.employment(), MON.toString(), "17:00", "18:00", PAPER)
                .andExpect(status().isCreated()), "$[0].request.id");
        putJson(w.admin(), "/overtime-requests/" + noPolicy + "/comp-choice", "{\"compChoice\":\"TOIL\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("toil-not-allowed"));

        UUID set = policySet(w, "TOIL", "TOIL2X", TOIL_RULES);
        assign(w, "TOIL", set, "\"targetType\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\"", "2026-01-01",
                null).andExpect(status().isCreated());

        // TUE: 3 h of TOIL overtime worked -> credited 6 h (ratio 2), no OT pay handed over
        approvedOt(w, a, tue, "17:00", "20:00", true);
        punch(w, a, tue, "08:00", "IN");
        punch(w, a, tue, "20:05", "OUT");
        recompute(w, a, tue, tue).andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("""
                select paid_minutes || '/' || toil_minutes from att.overtime_result where employment_id = ?
                   and work_date = ? and ot_category = 'OT-WD'""", String.class, a.employment(), tue))
                .isEqualTo("180/180");
        assertThat(ledger(a)).isEqualTo("EARN:360/180/-");
        inTx(w, () -> assertThat(results.overtime(a.employment(), tue, tue)).singleElement()
                .satisfies(o -> assertThat(o.paidMinutes()).isZero()));
        mvc.perform(get(BASE + "/employments/" + a.employment() + "/toil").with(as(w.admin())))
                .andExpect(jsonPath("$.availableMin").value(360))
                .andExpect(jsonPath("$.availableDays").value(0.75))
                .andExpect(jsonPath("$.allowed").value(true));

        // a TOIL leave of a half day draws 240 min; more than the balance is refused
        ADMIN.update("update att.leave_type set status = 'ACTIVE' where tenant_id = ? and code = 'TOIL'", w.tenant());
        postJson(w.admin(), "/leave-types/statutory", "{}").andExpect(status().isOk());
        ADMIN.update("update att.leave_type set status = 'ACTIVE' where tenant_id = ? and code = 'TOIL'", w.tenant());
        postJson(w.admin(), "/employments/" + a.employment() + "/leave-requests", """
                {"leaveTypeCode":"TOIL","startDate":"%s","endDate":"%s","reason":"Nghỉ bù"}"""
                .formatted(wed, wed.plusDays(1))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("insufficient-toil"));
        UUID leave = id(postJson(w.admin(), "/employments/" + a.employment() + "/leave-requests", """
                {"leaveTypeCode":"TOIL","startDate":"%s","endDate":"%s","endPart":"AM","reason":"Nghỉ bù"}"""
                .formatted(wed, wed)).andExpect(status().isCreated()), "$.id");
        decide(w.manager(), leave, "APPROVE");
        assertThat(ledger(a)).isEqualTo("EARN:360/180/- TAKE:-240/-120/-");

        // cancelling the approved TOIL leave gives its minutes back to the lot (BR-ATT-066 x 050); then take it again
        postJson(w.admin(), "/leave-requests/" + leave + "/cancel", "{\"reason\":\"Đổi kế hoạch\"}")
                .andExpect(status().isOk());
        assertThat(ledger(a)).isEqualTo("EARN:360/180/- TAKE:-240/-120/- ADJUST:240/120/-");
        mvc.perform(get(BASE + "/employments/" + a.employment() + "/toil").with(as(w.admin())))
                .andExpect(jsonPath("$.availableMin").value(360));
        leave = id(postJson(w.admin(), "/employments/" + a.employment() + "/leave-requests", """
                {"leaveTypeCode":"TOIL","startDate":"%s","endDate":"%s","endPart":"AM","reason":"Nghỉ bù"}"""
                .formatted(wed, wed)).andExpect(status().isCreated()), "$.id");
        decide(w.manager(), leave, "APPROVE");
        assertThat(ledger(a)).endsWith("ADJUST:240/120/- TAKE:-240/-120/-");

        // expiry after the end of the following month: the 120 min left are paid as 1 h of OT-WD
        LocalDate after = MON.plusMonths(2).withDayOfMonth(1);
        postJson(w.admin(), "/toil/expiry", "{\"asOf\":\"" + after + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.lots").value(1)).andExpect(jsonPath("$.paidOtMinutes").value(60));
        assertThat(ledger(a)).endsWith("EXPIRE:-120/-60/PAY");
        inTx(w, () -> {
            List<Dated> paid = results.toilPayout(a.employment(), after, after);
            assertThat(paid).singleElement().satisfies(d -> {
                assertThat(d.category()).isEqualTo("OT_HOURS.OT-WD");
                assertThat(d.quantity()).isEqualByComparingTo(new BigDecimal("1"));
            });
        });
        postJson(w.admin(), "/toil/expiry", "{\"asOf\":\"" + after + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.lots").value(0));

        // termination with FORFEIT: nothing goes to Payroll; an adjustment needs a reason
        approvedOt(w, c, tue, "17:00", "19:00", true);
        punch(w, c, tue, "08:00", "IN");
        punch(w, c, tue, "19:00", "OUT");
        recompute(w, c, tue, tue).andExpect(status().isOk());
        postJson(w.admin(), "/employments/" + c.employment() + "/toil-adjustments", "{\"minutes\":-60}")
                .andExpect(status().isUnprocessableContent());
        postJson(w.admin(), "/employments/" + c.employment() + "/toil-adjustments",
                "{\"minutes\":-60,\"reason\":\"Đã nghỉ bù ngoài hệ thống\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.availableMin").value(180));
        postJson(w.admin(), "/employments/" + c.employment() + "/toil-settlement",
                "{\"lastWorkingDay\":\"" + wed + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.availableMin").value(0));
        assertThat(ledger(c)).isEqualTo("EARN:240/120/- ADJUST:-60/-30/- TERMINATE:-180/-90/FORFEIT");
        inTx(w, () -> assertThat(results.toilPayout(c.employment(), wed, wed)).isEmpty());

        // switching back to PAY after approval is refused
        UUID approved = approvedOt(w, c, wed, "17:00", "18:00", false);
        putJson(w.admin(), "/overtime-requests/" + approved + "/comp-choice", "{\"compChoice\":\"TOIL\"}")
                .andExpect(status().isConflict());
    }

    // Dev3 ta-p2-r2 (D-ta-dev3-11): automatic settlement on people.EmployeeTerminated, close checklist item

    @Autowired
    org.springframework.context.ApplicationEventPublisher events;

    @Autowired
    vn.yourhrm.attendance.api.PayrollInbound payroll;

    void terminated(World w, Emp e, LocalDate lwd) {
        TenantContext.runWith(ctx(w), () -> events.publishEvent(
                new vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated(w.tenant(), w.le(), e.person(),
                        e.employment(), lwd.plusDays(1), vn.yourhrm.shared.common.id.Ids.newId(), null, "RESIGNATION",
                        null, null, lwd, lwd, null, null, null, List.of(), null, null, false)));
    }

    String checklistCodes(vn.yourhrm.support.TestFixtures.TestUser viewer, UUID period) throws Exception {
        return body(mvc.perform(get(BASE + "/attendance-periods/" + period + "/checklist").with(as(viewer)))
                .andExpect(status().isOk()));
    }

    @Test
    void leaverTimeOffIsSettledWhenPeopleReportsTheTermination() throws Exception {
        World w = world("att-toil-term");
        Emp a = employee(w);
        Emp b = employee(w);
        UUID periodRole = FIX.role(w.tenant(), "TA_PERIOD", false,
                vn.yourhrm.attendance.api.AttendancePermissions.PERIOD_VIEW);
        vn.yourhrm.support.TestFixtures.TestUser viewer = FIX.user(w.tenant(), "period-" + w.tenant() + "@test.local");
        FIX.assign(viewer, periodRole, "TENANT", List.of(), true, vn.yourhrm.support.TestFixtures.EPOCH, null);
        UUID set = policySet(w, "TOIL", "TOILPAY", """
                {"allowed":true,"ratio":1,"terminationAction":"PAY","minutesPerDay":480}""");
        assign(w, "TOIL", set, "\"targetType\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\"",
                "2026-01-01", null).andExpect(status().isCreated());
        LocalDate tue = MON.plusDays(1);
        LocalDate wed = MON.plusDays(2);
        for (Emp e : List.of(a, b)) {
            approvedOt(w, e, tue, "17:00", "19:00", true);
            punch(w, e, tue, "08:00", "IN");
            punch(w, e, tue, "19:00", "OUT");
            recompute(w, e, tue, tue).andExpect(status().isOk());
            assertThat(ledger(e)).isEqualTo("EARN:120/120/-");
        }
        // the period of MON's month (Payroll's calendar)
        LocalDate start = MON.withDayOfMonth(1);
        TenantContext.callWith(ctx(w), () -> payroll.deliver(
                new vn.yourhrm.attendance.api.PayrollInbound.PayCalendarPublished(
                        vn.yourhrm.shared.common.id.Ids.newId(), w.le(), vn.yourhrm.shared.common.id.Ids.newId(),
                        "FIXED_DAYS", new BigDecimal("26"), List.of(new vn.yourhrm.attendance.api.PayrollInbound
                        .PayPeriod(vn.yourhrm.shared.common.id.Ids.newId(), start,
                        start.withDayOfMonth(start.lengthOfMonth()), null, null, null)))));
        UUID period = ADMIN.queryForObject(
                "select id from att.attendance_period where tenant_id = ? and period_start = ?", UUID.class,
                w.tenant(), start);

        // both leave on WED (People scheduled it): TOIL still left -> checklist item TOIL_UNSETTLED (2)
        ADMIN.update("""
                update att.ext_hr_employment set last_working_date = ?, termination_date = ?
                 where tenant_id = ? and employment_id in (?, ?)""", wed, wed, w.tenant(), a.employment(),
                b.employment());
        assertThat(checklistCodes(viewer, period)).contains("\"code\":\"TOIL_UNSETTLED\",\"count\":2");

        // people.EmployeeTerminated for A: the 2 h left are paid on the last working day (OT_HOURS of the lot)
        terminated(w, a, wed);
        assertThat(ledger(a)).isEqualTo("EARN:120/120/- TERMINATE:-120/-120/PAY");
        assertThat(ADMIN.queryForObject("""
                select txn_date from att.toil_ledger where employment_id = ? and txn_type = 'TERMINATE'""",
                LocalDate.class, a.employment())).isEqualTo(wed);
        inTx(w, () -> assertThat(results.toilPayout(a.employment(), wed, wed)).singleElement().satisfies(d -> {
            assertThat(d.category()).isEqualTo("OT_HOURS.OT-WD");
            assertThat(d.quantity()).isEqualByComparingTo(new BigDecimal("2"));
        }));
        assertThat(checklistCodes(viewer, period)).contains("\"code\":\"TOIL_UNSETTLED\",\"count\":1");
        // the same event again (bus copy / redelivery): nothing more
        terminated(w, a, wed);
        assertThat(ledger(a)).isEqualTo("EARN:120/120/- TERMINATE:-120/-120/PAY");
        assertThat(ADMIN.queryForObject("""
                select status from att.inbox_message where consumer = 'att.ToilTermination' and tenant_id = ?
                 order by received_at limit 1""", String.class, w.tenant())).isEqualTo("PROCESSED");

        // B: settled by the event too; the checklist has no TOIL item left
        terminated(w, b, wed);
        assertThat(ledger(b)).endsWith("TERMINATE:-120/-120/PAY");
        assertThat(checklistCodes(viewer, period)).doesNotContain("TOIL_UNSETTLED");
    }
    // end Dev3 ta-p2-r2

    // Dev3 ta-p2-r3 (D-ta-r2-dev3-03): pending TOIL leave of a leaver, approval after the settlement

    String leaveState(UUID id) {
        return ADMIN.queryForObject("""
                select status || ' ' || end_date || ' ' || duration_days::numeric(6,1) from att.leave_request
                 where id = ?""", String.class, id);
    }

    long audits(World w, String action) {
        return ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and action = ?",
                Long.class, w.tenant(), action);
    }

    long notices(UUID user, String code) {
        return ADMIN.queryForObject("select count(*) from core.notification where recipient_user_id = ? "
                + "and event_code = ?", Long.class, user, code);
    }

    UUID toilLeave(World w, Emp e, LocalDate from, LocalDate to) throws Exception {
        return id(postJson(w.admin(), "/employments/" + e.employment() + "/leave-requests", """
                {"leaveTypeCode":"TOIL","startDate":"%s","endDate":"%s","reason":"Nghỉ bù"}"""
                .formatted(from, to)).andExpect(status().isCreated()), "$.id");
    }

    @Test
    void pendingTimeOffOfALeaverIsWithdrawnAfterTheLastWorkingDayAndNoApprovalOverdrawsTheSettledBalance()
            throws Exception {
        World w = world("att-toil-leaver");
        Emp a = employee(w);
        vn.yourhrm.support.TestFixtures.TestUser self = FIX.user(w.tenant(), "self-" + w.tenant() + "@test.local");
        ADMIN.update("update core.user_account set employment_id = ? where id = ?", a.employment(), self.userId());
        UUID set = policySet(w, "TOIL", "TOILPAY", """
                {"allowed":true,"ratio":1,"terminationAction":"PAY","minutesPerDay":480}""");
        assign(w, "TOIL", set, "\"targetType\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\"",
                "2026-01-01", null).andExpect(status().isCreated());
        postJson(w.admin(), "/leave-types/statutory", "{}").andExpect(status().isOk());
        ADMIN.update("update att.leave_type set status = 'ACTIVE' where tenant_id = ? and code = 'TOIL'", w.tenant());
        // 4 days of TOIL (480 min a day)
        postJson(w.admin(), "/employments/" + a.employment() + "/toil-adjustments",
                "{\"minutes\":1920,\"reason\":\"Số dư nghỉ bù mở đầu\"}").andExpect(status().isOk());
        LocalDate tue = MON.plusDays(1);
        LocalDate wed = MON.plusDays(2);
        LocalDate thu = MON.plusDays(3);
        LocalDate fri = MON.plusDays(4);
        UUID afterLwd = toilLeave(w, a, fri, fri);     // wholly after the last working day
        UUID across = toilLeave(w, a, wed, thu);       // WED (kept) + THU (after)
        UUID before = toilLeave(w, a, tue, tue);       // wholly before
        UUID afterWf = ADMIN.queryForObject("select workflow_instance_id from att.leave_request where id = ?",
                UUID.class, afterLwd);

        // People: last working day WED, then people.EmployeeTerminated
        ADMIN.update("""
                update att.ext_hr_employment set last_working_date = ?, termination_date = ?
                 where tenant_id = ? and employment_id = ?""", wed, wed, w.tenant(), a.employment());
        terminated(w, a, wed);

        // FRI withdrawn (workflow cancelled), WED-THU shortened to WED, TUE untouched
        assertThat(leaveState(afterLwd)).isEqualTo("WITHDRAWN " + fri + " 1.0");
        assertThat(ADMIN.queryForObject("select status from core.workflow_instance where id = ?", String.class,
                afterWf)).isEqualTo("CANCELLED");
        assertThat(leaveState(across)).isEqualTo("PENDING " + wed + " 1.0");
        assertThat(leaveState(before)).isEqualTo("PENDING " + tue + " 1.0");
        assertThat(audits(w, "TOIL_LEAVE_AUTO_WITHDRAW")).isEqualTo(1);
        assertThat(audits(w, "TOIL_LEAVE_AUTO_SHORTEN")).isEqualTo(1);
        assertThat(notices(self.userId(), "att.ToilLeaveWithdrawnOnTermination")).isEqualTo(1);
        assertThat(notices(self.userId(), "att.ToilLeaveShortenedOnTermination")).isEqualTo(1);
        // the settlement keeps the 2 days still pending (960 min) and pays the rest
        assertThat(ledger(a)).isEqualTo("ADJUST:1920/0/- TERMINATE:-960/0/PAY");

        // the same event again: no further change, audit or notice
        terminated(w, a, wed);
        assertThat(ledger(a)).isEqualTo("ADJUST:1920/0/- TERMINATE:-960/0/PAY");
        assertThat(leaveState(across)).isEqualTo("PENDING " + wed + " 1.0");
        assertThat(audits(w, "TOIL_LEAVE_AUTO_WITHDRAW") + audits(w, "TOIL_LEAVE_AUTO_SHORTEN")).isEqualTo(2);
        assertThat(audits(w, "TOIL_AUTO_SETTLE")).isEqualTo(1);
        assertThat(notices(self.userId(), "att.ToilLeaveWithdrawnOnTermination")).isEqualTo(1);

        // TUE approved after the settlement: drawn from the reserve
        decide(w.manager(), before, "APPROVE");
        assertThat(leaveState(before)).startsWith("APPROVED");
        assertThat(ledger(a)).endsWith("TERMINATE:-960/0/PAY TAKE:-480/0/-");

        // HR takes 240 min out by hand: WED is no longer covered, its approval is refused (no negative lot)
        postJson(w.admin(), "/employments/" + a.employment() + "/toil-adjustments",
                "{\"minutes\":-240,\"reason\":\"Đã nghỉ bù ngoài hệ thống\"}").andExpect(status().isOk());
        decide(w.manager(), across, "APPROVE");
        assertThat(leaveState(across)).startsWith("REJECTED");
        assertThat(ADMIN.queryForObject("select cancel_reason from att.leave_request where id = ?", String.class,
                across)).startsWith("toil-settled");
        assertThat(ADMIN.queryForObject("""
                select c.module_result ->> 'reason' from core.workflow_callback c
                  join core.workflow_instance i on i.tenant_id = c.tenant_id and i.id = c.workflow_instance_id
                 where i.subject_id = ?""", String.class, across)).isEqualTo("toil-settled");
        assertThat(audits(w, "TOIL_LEAVE_APPROVAL_BLOCKED")).isEqualTo(1);
        assertThat(notices(self.userId(), "att.ToilLeaveApprovalBlocked")).isEqualTo(1);
        // the freed reserve is settled as well; no lot is below zero, nothing is left
        assertThat(ledger(a)).endsWith("TAKE:-480/0/- ADJUST:-240/0/- TERMINATE:-240/0/PAY");
        assertThat(ADMIN.queryForObject("""
                select count(*) from (select sum(quantity_min) s from att.toil_ledger where employment_id = ?
                 group by lot_work_date, ot_category) l where s <> 0""", Long.class, a.employment())).isZero();
    }
    // end Dev3 ta-p2-r3
}
