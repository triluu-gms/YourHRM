package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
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

    /** A user who reads and issues payslips of the tenant (PAY-P2-12 checks). */
    TestUser payslipViewer(World w) {
        UUID role = FIX.role(w.tenant(), "PAY_SLIP", false, PayrollPermissions.PAYSLIP_VIEW,
                PayrollPermissions.PAYSLIP_SEND, PayrollPermissions.RUN_VIEW);
        TestUser u = FIX.user(w.tenant(), "pay-slip-" + w.tenant() + "@test.local");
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
        // PAY-P2-12: no money moves, the reversal is PAID at once, without bank file nor payslip
        assertThat(revRow.get("status")).isEqualTo("PAID");
        assertThat((BigDecimal) revRow.get("net_total")).isEqualByComparingTo(net.negate());
        assertThat(revRow.get("headcount")).isEqualTo(2);
        assertThat(ADMIN.queryForObject("select count(*) from pay.result_line where run_id = ?", Integer.class, run))
                .as("the original keeps its results").isEqualTo(lines);
        assertThat(ADMIN.queryForObject("select count(*) from pay.result_line where run_id = ?", Integer.class,
                reversal)).isEqualTo(lines);
        assertThat(ADMIN.queryForObject("""
                select coalesce(sum(amount), 0) from pay.result_line where run_id in (?, ?)""", BigDecimal.class, run,
                reversal)).isEqualByComparingTo(BigDecimal.ZERO);
        // year-to-date balances net to zero, the SI month is gone; PAY-P2-10: the original's PIT stays (REVERSED counts)
        // and the reversal carries the same rows negated in its own month, so the month nets to zero
        assertThat(ADMIN.queryForList("""
                select sum(amount) from pay.ytd_balance where employment_id = ? and balance_month = '2027-02-01'
                 group by balance_code""", BigDecimal.class, w.emp().employment()))
                .isNotEmpty().allMatch(a -> a.signum() == 0);
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.pit_withholding where run_id = ? and employment_id = ?""", Integer.class,
                run, w.emp().employment())).as("the original keeps its PIT rows").isOne();
        Map<String, Object> negated = ADMIN.queryForMap("""
                select tax_month, pit_amount, gross_taxable_amount from pay.pit_withholding
                 where run_id = ? and employment_id = ?""", reversal, w.emp().employment());
        Map<String, Object> original = ADMIN.queryForMap("""
                select tax_month, pit_amount, gross_taxable_amount from pay.pit_withholding
                 where run_id = ? and employment_id = ?""", run, w.emp().employment());
        assertThat(negated.get("tax_month").toString()).isEqualTo("2027-02-01");
        assertThat((BigDecimal) negated.get("pit_amount"))
                .isEqualByComparingTo(((BigDecimal) original.get("pit_amount")).negate());
        assertThat((BigDecimal) negated.get("gross_taxable_amount"))
                .isEqualByComparingTo(((BigDecimal) original.get("gross_taxable_amount")).negate());
        assertThat(ADMIN.queryForObject("""
                select coalesce(sum(w.gross_taxable_amount), 0) from pay.pit_withholding w
                  join pay.payroll_run r on r.id = w.run_id
                 where w.employment_id = ? and w.tax_month = '2027-02-01'
                   and r.status in ('SUBMITTED','APPROVED','PAID','CLOSED','REVERSED')""", BigDecimal.class,
                w.emp().employment())).as("the month-cumulative PIT base nets to zero")
                .isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.si_contribution where run_id = ? and superseded_at is null""", Integer.class,
                run)).isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.si_contribution where employment_id = ? and contribution_month = '2027-01-01'
                   and superseded_at is null""", Integer.class, w.emp().employment())).isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.outbox_event where aggregate_id = ? and event_type = 'pay.PayrollRunStatusChanged'
                   and payload->>'status' = 'REVERSED'""", Integer.class, run)).isOne();

        assertThat(ADMIN.queryForObject("select paid_at is not null from pay.payroll_run where id = ?",
                Boolean.class, reversal)).isTrue();
        assertThat(ADMIN.queryForList("""
                select payload->>'status' from pay.outbox_event where aggregate_id = ?
                   and event_type = 'pay.PayrollRunStatusChanged'""", String.class,
                reversal)).containsExactlyInAnyOrder("APPROVED", "PAID");
        assertThat(ADMIN.queryForObject("select count(*) from pay.bank_payment_file where run_id = ?", Integer.class,
                reversal)).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from pay.payslip where run_id = ?", Integer.class,
                reversal)).as("no payslip of a reversal run").isZero();
        TestUser slips = payslipViewer(w);
        postJson(slips, "/api/v1/payroll/payslips/runs/" + reversal + "/issue", "")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("reversal-no-payslip"));
        postJson(slips, "/api/v1/payroll/payslips/publish-due", "").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select count(*) from pay.payslip where run_id = ?", Integer.class,
                reversal)).isZero();
        // the original's payslips stay, labelled reversed
        mvc.perform(get("/api/v1/payroll/payslips").param("runId", run.toString()).with(as(slips)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].runReversed").value(true));

        // a reversed run is not reversed twice, nor is the reversal itself
        postJson(rev, BASE + "/" + run + "/reversals", "{\"reason\":\"again\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("run-not-paid"));
        postJson(rev, BASE + "/" + reversal + "/reversals", "{\"reason\":\"again\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("reversal-not-reversible"));
        // the period is paid again by a new REGULAR run (PAY-P2-33): the attendance version the reversed run consumed
        // is LOCKED, so the re-payment is submitted and approved without a new close hold: it inherits the hold that
        // locked the version
        UUID again = run(w, JAN1, "REGULAR");
        calculate(w, again).andExpect(status().isOk()).andExpect(jsonPath("$.totals.headcount").value(2));
        approve(w, again);
        List<UUID> originalHolds = ADMIN.queryForList("""
                select att_hold_id from pay.run_attendance_version where payroll_run_id = ? and superseded_at is null""",
                UUID.class, run);
        assertThat(ADMIN.queryForList("""
                select att_hold_id from pay.run_attendance_version where payroll_run_id = ? and superseded_at is null""",
                UUID.class, again)).as("the locked version's hold is inherited").isNotEmpty()
                .containsExactlyInAnyOrderElementsOf(originalHolds);
        assertThat(ADMIN.queryForObject("select net_total from pay.payroll_run where id = ?", BigDecimal.class, again))
                .isEqualByComparingTo(net);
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

    /**
     * PAY-P2-11: February paid January's retro delta; February is reversed, so the delta is pending again (items
     * CANCELLED, case DETECTED with a reference to the reversal) and the next paying run pays it once.
     */
    @Test
    void retroPaidByAReversedRunIsPendingAgainAndPaidOnceByTheReRun() throws Exception {
        LocalDate feb1 = LocalDate.of(2027, 2, 1);
        World w = world("pay-reversal-retro");
        TestUser rev = reverser(w);
        Emp a = w.emp();
        closeAttendance(w, JAN1, 26, null);
        UUID jan = run(w, JAN1, "REGULAR");
        approve(w, jan);
        salaryChange(w, a, JAN1, "22000000");
        closeAttendance(w, feb1, 26, null);
        UUID feb = run(w, feb1, "REGULAR");
        approve(w, feb);
        postJson(w.pay(), BASE + "/" + feb + "/paid", "{\"paidOn\":\"2027-03-05\"}").andExpect(status().isOk());
        UUID caseId = ADMIN.queryForObject("select id from pay.retro_case where target_run_id = ? and status = 'PAID'",
                UUID.class, feb);
        assertThat(ADMIN.queryForObject("""
                select delta_amount from pay.retro_item where target_run_id = ? and component_code = 'BASE_SALARY'
                   and status = 'PAID'""", BigDecimal.class, feb)).isEqualByComparingTo("2000000");

        String body = postJson(rev, BASE + "/" + feb + "/reversals", "{\"reason\":\"sai ngân hàng\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        decide(w.owner(), UUID.fromString(JsonPath.read(body, "$.id")));
        assertThat(PayrollRunIT.runStatus(feb)).isEqualTo("REVERSED");
        UUID reversal = ADMIN.queryForObject("select id from pay.payroll_run where reverses_run_id = ?", UUID.class,
                feb);

        // nothing deleted: the items stay, CANCELLED; the case is pending again and points at the reversal
        assertThat(ADMIN.queryForList("select distinct status from pay.retro_item where target_run_id = ?",
                String.class, feb)).containsExactly("CANCELLED");
        Map<String, Object> c = ADMIN.queryForMap("""
                select status, target_run_id, resolved_at, note, cause_refs::text as refs from pay.retro_case
                 where id = ?""", caseId);
        assertThat(c.get("status")).isEqualTo("DETECTED");
        assertThat(c.get("target_run_id")).isNull();
        assertThat(c.get("resolved_at")).isNull();
        assertThat((String) c.get("note")).contains("-REV");
        assertThat((String) c.get("refs")).contains("reversal:" + reversal);
        // the change is not detected a second time
        postJson(w.pay(), "/api/v1/payroll/retro/detect", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.detected").value(0));

        // the next regular run (March) pays the delta once; a REGULAR re-run of February cannot be approved since a
        // reversal leaves T&A's period LOCKED (X-03 / GAP-028)
        LocalDate mar1 = LocalDate.of(2027, 3, 1);
        ADMIN.execute("call sys.create_range_partitions('att.attendance_result_line', 'month', '" + mar1 + "', 1)");
        ADMIN.execute("call sys.create_range_partitions('pay.result_line', 'month', '" + mar1 + "', 1)");
        closeAttendance(w, mar1, 26, null);
        UUID again = run(w, mar1, "REGULAR");
        approve(w, again);
        assertThat(ADMIN.queryForObject("select status from pay.retro_case where id = ?", String.class, caseId))
                .isEqualTo("PAID");
        assertThat(ADMIN.queryForObject("select target_run_id from pay.retro_case where id = ?", UUID.class, caseId))
                .isEqualTo(again);
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.retro_item where target_run_id = ? and component_code = 'BASE_SALARY'""",
                Integer.class, again)).isOne();
        assertThat(ADMIN.queryForObject("""
                select delta_amount from pay.retro_item where target_run_id = ? and component_code = 'BASE_SALARY'
                   and status = 'PAID'""", BigDecimal.class, again)).isEqualByComparingTo("2000000");
        assertThat(ADMIN.queryForObject("""
                select coalesce(sum(delta_amount), 0) from pay.retro_item where employment_id = ?
                   and component_code = 'BASE_SALARY' and status = 'PAID'""", BigDecimal.class, a.employment()))
                .as("paid exactly once").isEqualByComparingTo("2000000");
        postJson(w.pay(), "/api/v1/payroll/retro/detect", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.detected").value(0));
    }
}
