package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Retro pay (US-PAY-086, decision P14-03): January is approved at 20,000,000; afterwards People raises the salary
 * from 1 January to 22,000,000 and T&amp;A sends a retro delta of -2 worked days for January with February's result.
 * The February REGULAR run recalculates January as known now and pays the per-component deltas as {@code RETRO:2027-01}
 * lines (PIT in February), records the retro items, restates January's SI history on approval and replays
 * identically.
 */
class RetroPayIT extends RunWorldSupport {

    static final LocalDate FEB1 = LocalDate.of(2027, 2, 1);

    BigDecimal item(UUID run, String code, String column) {
        return ADMIN.queryForObject("select " + column + " from pay.retro_item where target_run_id = ?"
                + " and component_code = ? and status <> 'CANCELLED'", BigDecimal.class, run, code);
    }

    @Test
    void theNextRunPaysTheRecalculatedDeltaOfThePaidPeriod() throws Exception {
        World w = world("pay-retro-pay");
        Emp a = w.emp();
        Att janAtt = closeAttendance(w, JAN1, 26, null);
        UUID jan = run(w, JAN1, "REGULAR");
        approve(w, jan);

        salaryChange(w, a, JAN1, "22000000");
        closeAttendance(w, FEB1, 26, (period, result) -> """
                insert into att.attendance_result_line (tenant_id, result_id, period_start, employment_id,
                       segment_from, segment_to, legal_entity_id, category_code, quantity, unit, is_retro,
                       original_period_id, original_result_id, original_segment_from, retro_reason)
                values ('%s', '%s', '2027-02-01', '%s', '2027-02-01', '2027-02-28', '%s', 'WORKED_DAYS', -2, 'DAY',
                        true, '%s', '%s', '2027-01-01', 'CORRECTION');
                """.formatted(w.tenant(), result, a.employment(), w.le(), janAtt.period(), janAtt.result()));

        UUID feb = run(w, FEB1, "REGULAR");
        calculate(w, feb).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"));
        // January as known now: 24 of 26 days at 22,000,000
        BigDecimal recalculated = new BigDecimal("22000000").multiply(new BigDecimal("24"))
                .divide(new BigDecimal("26"), 0, java.math.RoundingMode.HALF_UP);
        BigDecimal baseDelta = recalculated.subtract(new BigDecimal("20000000"));
        assertThat(item(feb, "BASE_SALARY", "delta_amount")).isEqualByComparingTo(baseDelta);
        assertThat(item(feb, "BASE_SALARY", "original_amount")).isEqualByComparingTo("20000000");
        assertThat(item(feb, "SI_EE", "delta_amount")).isEqualByComparingTo("160000");
        assertThat(item(feb, "SI_ER", "delta_amount")).isPositive();
        mvc.perform(get(BASE + "/" + feb + "/employees/" + a.employment()).with(as(w.pay())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[?(@.detail=='RETRO:2027-01' && @.componentCode=='BASE_SALARY')]"
                        + ".amount").value(baseDelta.doubleValue()))
                .andExpect(jsonPath("$.lines[?(@.detail=='RETRO:2027-01' && @.componentCode=='BASE_SALARY')]"
                        + ".retroOfPeriod").value("2027-01-01"))
                .andExpect(jsonPath("$.lines[?(@.detail=='RETRO:2027-01' && @.componentCode=='SI_EE')].amount")
                        .value(160000.0))
                .andExpect(jsonPath("$.employee.gross").value(new BigDecimal("22000000").add(baseDelta)
                        .doubleValue()));
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.result_line where run_id = ? and retro_of_period = '2027-01-01'""",
                Integer.class, feb)).isGreaterThanOrEqualTo(4);
        // PIT in the payment month: the delta is in February's taxable income
        assertThat(ADMIN.queryForObject("select gross_taxable_amount from pay.pit_withholding where run_id = ?",
                BigDecimal.class, feb)).isEqualByComparingTo(new BigDecimal("22000000").add(baseDelta));

        // a recalculation rewrites, never duplicates; the replay matches
        calculate(w, feb).andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.retro_item where target_run_id = ? and component_code = 'BASE_SALARY'""",
                Integer.class, feb)).isOne();
        postJson(w.pay(), BASE + "/" + feb + "/reproduce", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(1));
        mvc.perform(get("/api/v1/payroll/retro/report").param("targetRunId", feb.toString()).with(as(w.pay())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.componentCode=='BASE_SALARY')].status").value("INCLUDED"))
                .andExpect(jsonPath("$[?(@.componentCode=='BASE_SALARY')].originMonth").value("2027-01-01"))
                .andExpect(jsonPath("$[?(@.componentCode=='BASE_SALARY')].cause").value("SALARY"));
        mvc.perform(get("/api/v1/payroll/retro/report").param("targetRunId", feb.toString()).with(as(w.other())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));

        // approved: items and case PAID, January's SI history restated by February's run
        postJson(w.pay(), BASE + "/" + feb + "/submit", "").andExpect(status().isOk());
        decide(w.hr(), feb);
        decide(w.owner(), feb);
        assertThat(PayrollRunIT.runStatus(feb)).isEqualTo("APPROVED");
        assertThat(ADMIN.queryForObject("""
                select string_agg(distinct status, ',') from pay.retro_item where target_run_id = ?""", String.class,
                feb)).isEqualTo("PAID");
        assertThat(ADMIN.queryForObject("select status from pay.retro_case where target_run_id = ?", String.class,
                feb)).isEqualTo("PAID");
        assertThat(ADMIN.queryForObject("""
                select run_id from pay.si_contribution where employment_id = ? and contribution_month = '2027-01-01'
                   and insurance_type = 'SI' and superseded_at is null""", UUID.class, a.employment()))
                .isEqualTo(feb);
        // nothing new to detect
        postJson(w.pay(), "/api/v1/payroll/retro/detect", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.detected").value(0));
    }
}
