package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.IncomeConfirmationSource;
import vn.yourhrm.people.api.IncomeConfirmationSource.MonthIncome;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestIncomeSource;

/**
 * PAY-P2C-06 (IN-20, BR-PPL-132): Payroll's {@link IncomeConfirmationSource} for People's income confirmation letters
 * counts only the PAID / CLOSED runs of the employment, by month of the payment date, gross = earnings and net =
 * take-home pay; a reversed run and its reversal cancel out; an approved but unpaid run does not count.
 */
class PeopleIncomeSourceIT extends RunWorldSupport {

    @Autowired
    List<IncomeConfirmationSource> sources;

    IncomeConfirmationSource payroll() {
        return sources.stream().filter(s -> !(s instanceof TestIncomeSource)).findFirst().orElseThrow();
    }

    List<MonthIncome> income(World w, UUID employment) throws Exception {
        var out = new java.util.concurrent.atomic.AtomicReference<List<MonthIncome>>();
        in(w.pay(), () -> out.set(payroll().income(employment, YearMonth.of(2027, 1), YearMonth.of(2027, 12))));
        return out.get();
    }

    /** The month of the run's payment date as the rule reads it (payment date, else the day it was marked paid). */
    YearMonth payMonth(UUID run) {
        LocalDate d = ADMIN.queryForObject("""
                select coalesce(payment_date, (paid_at at time zone 'Asia/Ho_Chi_Minh')::date, period_month)
                  from pay.payroll_run where id = ?""", LocalDate.class, run);
        return YearMonth.from(d);
    }

    Map<String, Object> amounts(UUID run, UUID employment) {
        return ADMIN.queryForMap("select gross_amount, net_amount from pay.run_employee where run_id = ? "
                + "and employment_id = ?", run, employment);
    }

    @Test
    void paidRunsCountByPaymentMonthUnpaidDoNotAndAReversalCancelsOut() throws Exception {
        World w = world("pay-income", "20000000", "15000000");
        UUID emp = w.emp().employment();
        assertThat(payroll().toString()).contains("Payroll");

        closeAttendance(w, JAN1, 26, null);
        UUID jan = run(w, JAN1, "REGULAR");
        approve(w, jan);
        postJson(w.pay(), BASE + "/" + jan + "/paid", "{\"paidOn\":\"2027-02-05\"}").andExpect(status().isOk());

        LocalDate feb1 = JAN1.plusMonths(1);
        closeAttendance(w, feb1, 24, null);
        UUID feb = run(w, feb1, "REGULAR");
        approve(w, feb);
        // APPROVED, not paid yet: not counted
        assertThat(income(w, emp)).extracting(MonthIncome::month).containsExactly(payMonth(jan));
        postJson(w.pay(), BASE + "/" + feb + "/paid", "{\"paidOn\":\"2027-03-05\"}").andExpect(status().isOk());

        assertThat(payMonth(jan)).isNotEqualTo(payMonth(feb));
        List<MonthIncome> rows = income(w, emp);
        assertThat(rows).extracting(MonthIncome::month).containsExactly(payMonth(jan), payMonth(feb));
        Map<String, Object> j = amounts(jan, emp);
        Map<String, Object> f = amounts(feb, emp);
        assertThat(rows.get(0).gross()).isEqualByComparingTo((BigDecimal) j.get("gross_amount"));
        assertThat(rows.get(0).net()).isEqualByComparingTo((BigDecimal) j.get("net_amount"));
        assertThat(rows.get(1).gross()).isEqualByComparingTo((BigDecimal) f.get("gross_amount"));
        assertThat(rows.get(1).net()).isEqualByComparingTo((BigDecimal) f.get("net_amount"));
        assertThat(rows.get(0).gross()).isGreaterThan(rows.get(0).net()).isPositive();
        assertThat(rows).allMatch(r -> "VND".equals(r.currency()));
        // another employment's runs are not mixed in
        assertThat(income(w, w.emps().get(1).employment()).get(0).gross())
                .isEqualByComparingTo((BigDecimal) amounts(jan, w.emps().get(1).employment()).get("gross_amount"));

        // February reversed: the original (REVERSED) and the reversal run (PAID, negated) cancel out in that month
        UUID role = FIX.role(w.tenant(), "PAY_REV", false, PayrollPermissions.RUN_REVERSE, PayrollPermissions.RUN_VIEW);
        TestUser rev = FIX.user(w.tenant(), "pay-rev-" + w.tenant() + "@test.local");
        FIX.assign(rev, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        String body = postJson(rev, BASE + "/" + feb + "/reversals", "{\"reason\":\"sai ngân hàng\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        decide(w.owner(), UUID.fromString(JsonPath.read(body, "$.id")));
        assertThat(PayrollRunIT.runStatus(feb)).isEqualTo("REVERSED");

        assertThat(income(w, emp)).extracting(MonthIncome::month).containsExactly(payMonth(jan));
    }
}
