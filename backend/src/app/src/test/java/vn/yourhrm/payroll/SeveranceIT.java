package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated;
import vn.yourhrm.people.api.SeparationEvents.ServicePeriod;
import vn.yourhrm.people.api.SeparationEvents.TerminationScheduled;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Severance and job-loss allowance (US-PAY-088, decision P14-05): People's service periods with
 * {@code EmployeeTerminated}, less the period already paid and the unemployment-insurance months of the SI history
 * (opening balances), years rounded to half years, the 6-month average salary from the salary history; published as
 * {@code pay.SeveranceComputed} and paid by the final settlement run without PIT. Rule values are examples
 * [verify-legal].
 */
class SeveranceIT extends RunWorldSupport {

    static final LocalDate FEB1 = LocalDate.of(2027, 2, 1);
    static final LocalDate FEB15 = LocalDate.of(2027, 2, 15);
    static final String FS = "/api/v1/payroll/final-settlements";

    @Test
    void severanceServiceAndAmountArePaidByTheSettlementRun() throws Exception {
        World w = world("pay-severance");
        Emp a = w.emp();
        TestLegalParameters.define(w.tenant(), PayrollLegalKeys.FINAL_SETTLEMENT_DEADLINE_WORKING_DAYS,
                new BigDecimal("14"));
        TestLegalParameters.define(w.tenant(), PayrollLegalKeys.SEVERANCE_MONTHS_PER_YEAR, new BigDecimal("0.5"));
        TestLegalParameters.define(w.tenant(), PayrollLegalKeys.SEVERANCE_HALF_YEAR_MONTHS, new BigDecimal("6"));
        TestLegalParameters.define(w.tenant(), PayrollLegalKeys.SEVERANCE_BASIS_MONTHS, new BigDecimal("6"));
        TestLegalParameters.define(w.tenant(), PayrollLegalKeys.JOB_LOSS_MONTHS_PER_YEAR, BigDecimal.ONE);
        TestLegalParameters.define(w.tenant(), PayrollLegalKeys.JOB_LOSS_MIN_MONTHS, new BigDecimal("2"));
        // salary history: 20,000,000, then 26,000,000 from November 2026
        salaryChange(w, a, LocalDate.of(2026, 11, 1), "26000000");
        // 24 months of unemployment insurance from the opening balances
        for (int i = 0; i < 24; i++) {
            ADMIN.update("""
                    insert into pay.si_contribution (tenant_id, employment_id, person_id, legal_entity_id,
                           contribution_month, insurance_type, source, status, import_job_id)
                    values (?, ?, ?, ?, ?, 'UI', 'OPENING', 'CONTRIBUTE', ?)""", w.tenant(), a.employment(),
                    a.person(), w.le(), LocalDate.of(2015, 1, 1).plusMonths(i), Ids.newId());
        }

        UUID separation = Ids.newId();
        in(w.pay(), () -> events.publishEvent(new TerminationScheduled(w.tenant(), w.le(), a.person(),
                a.employment(), FEB15, separation, Ids.newId(), "QD-02", "MUTUAL_AGREEMENT", "MUTUAL", "ART34",
                "MUTUAL", null, LocalDate.of(2027, 1, 15), FEB15, FEB15, 0, "CALENDAR", 0, List.of(), false, FEB15,
                null, "SEVERANCE_ALLOWANCE", "ELIGIBLE", false, false)));
        in(w.pay(), () -> events.publishEvent(new EmployeeTerminated(w.tenant(), w.le(), a.person(), a.employment(),
                FEB15, separation, Ids.newId(), "MUTUAL_AGREEMENT", "ART34", "MUTUAL", FEB15, FEB15, 0,
                "SEVERANCE_ALLOWANCE", "ELIGIBLE", List.of(
                        new ServicePeriod("WORKED", LocalDate.of(2014, 1, 1), FEB15, a.employment()),
                        new ServicePeriod("PAID_SEVERANCE", LocalDate.of(2014, 1, 1), LocalDate.of(2014, 12, 31),
                                null)), FEB15, true, false)));

        // 157.5 months - 12 paid - 24 UI = 121.5 months = 10.5 years; basis (3 x 20M + 3 x 26M) / 6 = 23M
        String list = mvc.perform(get(FS).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].severanceKind").value("SEVERANCE"))
                .andExpect(jsonPath("$[0].serviceMonths").value(157.5))
                .andExpect(jsonPath("$[0].paidServiceMonths").value(12.0))
                .andExpect(jsonPath("$[0].uiMonthsExcluded").value(24.0))
                .andExpect(jsonPath("$[0].severanceYears").value(10.5))
                .andExpect(jsonPath("$[0].severanceBasisAmount").value(23000000))
                .andExpect(jsonPath("$[0].severanceAmount").value(120750000))
                .andReturn().getResponse().getContentAsString();
        UUID fs = UUID.fromString(com.jayway.jsonpath.JsonPath.read(list, "$[0].id"));
        assertThat(ADMIN.queryForObject("""
                select payload ->> 'kind' from pay.outbox_event
                 where aggregate_id = ? and event_type = 'pay.SeveranceComputed'""", String.class, fs))
                .isEqualTo("SEVERANCE");

        // HR decides it is a job loss: 1 month per year
        postJson(w.pay(), FS + "/" + fs + "/severance", "{\"kind\":\"JOB_LOSS_ALLOWANCE\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.severanceKind").value("JOB_LOSS"))
                .andExpect(jsonPath("$.severanceAmount").value(241500000));
        postJson(w.pay(), FS + "/" + fs + "/severance", """
                {"servicePeriods":[{"kind":"WORKED","from":"2027-02-01","to":"2027-01-01"}]}""")
                .andExpect(status().isUnprocessableContent());

        // paid by the settlement run, outside the PIT base [verify-legal]
        closeAttendance(w, FEB1, 11, null);
        UUID run = id(postJson(w.pay(), BASE, """
                {"payGroupId":"%s","payPeriodId":"%s","runType":"FINAL_SETTLEMENT","finalSettlementId":"%s"}"""
                .formatted(w.group(), period(w, FEB1), fs)).andExpect(status().isCreated()));
        calculate(w, run).andExpect(status().isOk());
        mvc.perform(get(BASE + "/" + run + "/employees/" + a.employment()).with(as(w.pay())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[?(@.componentCode=='JOB_LOSS_PAY')].amount").value(241500000.0))
                .andExpect(jsonPath("$.lines[?(@.componentCode=='JOB_LOSS_PAY')].taxable").value(0.0));
        assertThat(ADMIN.queryForObject("select gross_taxable_amount from pay.pit_withholding where run_id = ?",
                BigDecimal.class, run)).isLessThan(new BigDecimal("241500000"));
        // a changed severance makes the calculated run stale
        postJson(w.pay(), FS + "/" + fs + "/severance", "{\"kind\":\"SEVERANCE_ALLOWANCE\"}")
                .andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select stale_reason from pay.payroll_run where id = ?", String.class, run))
                .isEqualTo("SEVERANCE_CHANGED");
    }
}
