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
}
