package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-PAY-079 (Payroll P2 Dev2): a PAID run is reversed through a request approved by a second person; the reversal is
 * a CORRECTION run with the opposite results, nothing is deleted, the year-to-date balances net to zero, the original's
 * PIT no longer counts, the SI history of the month goes away, and the period can be paid again by a new run.
 */
class RunReversalIT extends RunWorldSupport {

    /** A fresh user allowed to ask for reversals (the pay officer's grants are cached by the world setup). */
    TestUser reverser(World w) {
        UUID role = FIX.role(w.tenant(), "PAY_REV", false, PayrollPermissions.RUN_REVERSE, PayrollPermissions.RUN_VIEW);
        TestUser u = FIX.user(w.tenant(), "pay-rev-" + w.tenant() + "@test.local");
        FIX.assign(u, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return u;
    }

    @Test
    void aPaidRunIsReversedAfterASecondApprovalAndThePeriodCanBePaidAgain() throws Exception {
        World w = world("pay-reversal", "20000000", "15000000");
        TestUser rev = reverser(w);
        closeAttendance(w, JAN1, 26, null);
        UUID run = run(w, JAN1, "REGULAR");
        approve(w, run);

        // not paid yet: nothing to reverse
        postJson(rev, BASE + "/" + run + "/reversals", "{\"reason\":\"sai ngân hàng\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("run-not-paid"));
        postJson(w.pay(), BASE + "/" + run + "/paid", "{\"paidOn\":\"2027-02-05\"}").andExpect(status().isOk());
        BigDecimal net = ADMIN.queryForObject("select net_total from pay.payroll_run where id = ?", BigDecimal.class,
                run);
        assertThat(net).isPositive();
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.si_contribution where run_id = ? and superseded_at is null""", Integer.class,
                run)).isPositive();
        int lines = ADMIN.queryForObject("select count(*) from pay.result_line where run_id = ?", Integer.class, run);

        postJson(rev, BASE + "/" + run + "/reversals", "{\"reason\":\" \"}")
                .andExpect(status().isUnprocessableContent());
        String body = postJson(rev, BASE + "/" + run + "/reversals", "{\"reason\":\"sai ngân hàng\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        UUID request = UUID.fromString(JsonPath.read(body, "$.id"));
        postJson(rev, BASE + "/" + run + "/reversals", "{\"reason\":\"again\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("reversal-pending"));
        assertThat(PayrollRunIT.runStatus(run)).as("nothing changes before the approval").isEqualTo("PAID");

        decide(w.owner(), request);

        assertThat(PayrollRunIT.runStatus(run)).isEqualTo("REVERSED");
        mvc.perform(get(BASE + "/" + run + "/reversals").with(as(rev))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("APPLIED"))
                .andExpect(jsonPath("$[0].decidedBy").value(w.owner().userId().toString()));
        Map<String, Object> revRow = ADMIN.queryForMap("""
                select id, run_type, run_subtype_code, status, net_total, headcount from pay.payroll_run
                 where reverses_run_id = ?""", run);
        UUID reversal = (UUID) revRow.get("id");
        assertThat(revRow.get("run_type")).isEqualTo("CORRECTION");
        assertThat(revRow.get("run_subtype_code")).isEqualTo("REVERSAL");
        assertThat(revRow.get("status")).isEqualTo("APPROVED");
        assertThat((BigDecimal) revRow.get("net_total")).isEqualByComparingTo(net.negate());
        assertThat(revRow.get("headcount")).isEqualTo(2);
        assertThat(ADMIN.queryForObject("select count(*) from pay.result_line where run_id = ?", Integer.class, run))
                .as("the original keeps its results").isEqualTo(lines);
        assertThat(ADMIN.queryForObject("select count(*) from pay.result_line where run_id = ?", Integer.class,
                reversal)).isEqualTo(lines);
        assertThat(ADMIN.queryForObject("""
                select coalesce(sum(amount), 0) from pay.result_line where run_id in (?, ?)""", BigDecimal.class, run,
                reversal)).isEqualByComparingTo(BigDecimal.ZERO);
        // year-to-date balances net to zero, the original's PIT is out of the ledger, the SI month is gone
        assertThat(ADMIN.queryForList("""
                select sum(amount) from pay.ytd_balance where employment_id = ? and balance_month = '2027-02-01'
                 group by balance_code""", BigDecimal.class, w.emp().employment()))
                .isNotEmpty().allMatch(a -> a.signum() == 0);
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.pit_withholding w join pay.payroll_run r on r.id = w.run_id
                 where w.employment_id = ? and r.status in ('SUBMITTED','APPROVED','PAID','CLOSED')""", Integer.class,
                w.emp().employment())).isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.si_contribution where run_id = ? and superseded_at is null""", Integer.class,
                run)).isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.si_contribution where employment_id = ? and contribution_month = '2027-01-01'
                   and superseded_at is null""", Integer.class, w.emp().employment())).isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.outbox_event where aggregate_id = ? and event_type = 'pay.PayrollRunStatusChanged'
                   and payload->>'status' = 'REVERSED'""", Integer.class, run)).isOne();

        // a reversed run is not reversed twice, nor is the reversal itself
        postJson(rev, BASE + "/" + run + "/reversals", "{\"reason\":\"again\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("run-not-paid"));
        postJson(rev, BASE + "/" + reversal + "/reversals", "{\"reason\":\"again\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("reversal-not-reversible"));
        // the period is paid again by a new REGULAR run
        UUID again = run(w, JAN1, "REGULAR");
        calculate(w, again).andExpect(status().isOk()).andExpect(jsonPath("$.totals.headcount").value(2));
    }

    @Test
    void aReversalNobodyElseCanApproveIsRefusedAndAWithdrawnRequestChangesNothing() throws Exception {
        World w = world("pay-reversal-4eyes", "20000000");
        TestUser rev = reverser(w);
        UUID ownerRole = FIX.role(w.tenant(), "PAY_REV_OWNER", false, PayrollPermissions.RUN_REVERSE,
                PayrollPermissions.RUN_VIEW);
        FIX.assign(w.owner(), ownerRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        closeAttendance(w, JAN1, 26, null);
        UUID bonus = run(w, JAN1, "REGULAR");
        approve(w, bonus);
        postJson(w.pay(), BASE + "/" + bonus + "/paid", "{\"paidOn\":\"2027-02-05\"}").andExpect(status().isOk());

        // the owner asks and is the only possible approver: Core refuses to start it, the request is FAILED
        postJson(w.owner(), BASE + "/" + bonus + "/reversals", "{\"reason\":\"trùng\"}")
                .andExpect(status().isUnprocessableContent());
        assertThat(ADMIN.queryForList("select status from pay.run_reversal where original_run_id = ?", String.class,
                bonus)).containsExactly("FAILED");
        assertThat(PayrollRunIT.runStatus(bonus)).isEqualTo("PAID");

        // withdrawn by Payroll: the approval is cancelled
        String body = postJson(rev, BASE + "/" + bonus + "/reversals", "{\"reason\":\"trùng\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID mine = UUID.fromString(JsonPath.read(body, "$.id"));
        postJson(rev, BASE + "/" + bonus + "/reversals/" + mine + "/withdraw", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WITHDRAWN"));
        postJson(rev, BASE + "/" + bonus + "/reversals/" + mine + "/withdraw", "")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("reversal-not-pending"));
        assertThat(PayrollRunIT.runStatus(bonus)).isEqualTo("PAID");
        assertThat(ADMIN.queryForObject("select count(*) from pay.payroll_run where reverses_run_id = ?",
                Integer.class, bonus)).isZero();
    }
}
