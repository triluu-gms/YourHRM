package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-PAY-013 (Phase 2): a USD salary is converted to VND with the Core exchange rate of the policy (default BANK_BUY
 * on the pay date) before the kernel, so SI and PIT are computed in VND; the rate used is kept per run
 * ({@code pay.fx_conversion}) and in the input snapshot. No rate on or before the date is a 422 {@code fx-rate-missing}.
 * Without a policy the run shows the WARN exception {@code FX_DEFAULT_POLICY} (decision PAY-P2-02).
 */
class FxConversionIT extends RunWorldSupport {

    BigDecimal amount(UUID run, Emp e, String code) {
        return ADMIN.queryForObject("""
                select sum(l.amount) from pay.result_line l where l.run_id = ? and l.employment_id = ?
                   and l.component_code = ?""", BigDecimal.class, run, e.employment(), code);
    }

    @Test
    void aUsdSalaryIsPaidInVndAtThePolicysRate() throws Exception {
        World w = world("pay-fx");
        Emp e = w.emp();
        UUID role = FIX.role(w.tenant(), "PAY_FX", false, PayrollPermissions.FX_VIEW, PayrollPermissions.FX_UPDATE,
                PayrollPermissions.SIMULATION_RUN);
        TestUser fx = FIX.user(w.tenant(), "fx-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(fx, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        // People corrects the hire salary to USD 1,000 a month
        UUID original = ADMIN.queryForObject("""
                select salary_record_id from pay.ext_hr_salary where tenant_id = ? and employment_id = ?""",
                UUID.class, w.tenant(), e.employment());
        in(w.pay(), () -> events.publishEvent(new SalaryChanged(w.tenant(), w.le(), e.person(), e.employment(),
                JAN1.minusYears(1), "CORRECTION", Ids.newId(), original, "GROSS", "MONTHLY", new BigDecimal("1000"),
                null, List.of(), null, "USD", null, null, null, List.of(), "HIRE", null, JAN1.minusYears(1), null,
                null, null, null, null, false, null, false)));
        // the tenant's bank buying rate: 24,900 on 2 Feb (the January pay date is 5 Feb), 26,000 on 6 Feb
        ADMIN.update("""
                insert into core.currency (currency_code, name_vi, name_en, minor_units) values
                  ('VND', 'Đồng Việt Nam', 'Vietnamese dong', 0), ('USD', 'Đô la Mỹ', 'US dollar', 2)
                on conflict do nothing""");
        ADMIN.update("""
                insert into core.exchange_rate (tenant_id, from_currency, to_currency, rate_type, rate_date, rate, source)
                values (?, 'USD', 'VND', 'BANK_BUY', '2027-02-02', 24900, 'VCB'),
                       (?, 'USD', 'VND', 'BANK_BUY', '2027-02-06', 26000, 'VCB')""", w.tenant(), w.tenant());

        closeAttendance(w, JAN1, 26, null);
        UUID run = run(w, JAN1, "REGULAR");
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"));
        assertThat(amount(run, e, "BASE_SALARY")).isEqualByComparingTo("24900000");
        // SI in VND on the converted salary: 8% of 24,900,000
        assertThat(amount(run, e, "SI_EE")).isEqualByComparingTo("1992000");
        mvc.perform(get("/api/v1/payroll/runs/" + run + "/fx-conversions").with(as(fx)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].employmentId").value(e.employment().toString()))
                .andExpect(jsonPath("$[0].applied.fromCurrency").value("USD"))
                .andExpect(jsonPath("$[0].applied.rateType").value("BANK_BUY"))
                .andExpect(jsonPath("$[0].applied.rateDateRule").value("PAY_DATE"))
                .andExpect(jsonPath("$[0].applied.askedDate").value("2027-02-05"))
                .andExpect(jsonPath("$[0].applied.rateDate").value("2027-02-02"))
                .andExpect(jsonPath("$[0].applied.rate").value(24900))
                .andExpect(jsonPath("$[0].applied.defaultPolicy").value(true));
        // PAY-P2-02: no policy -> the default is used, the run is not blocked, the employee shows a WARN
        assertThat(exceptions(w, run, e)).contains("FX_DEFAULT_POLICY").contains("WARN").doesNotContain("BLOCK");
        assertThat(ADMIN.queryForObject("""
                select payload::text like '%"fx"%' from pay.run_input_snapshot
                 where tenant_id = ? and run_id = ? and employment_id = ?""", Boolean.class, w.tenant(), run,
                e.employment())).isTrue();
        mvc.perform(get("/api/v1/payroll/runs/" + run + "/fx-conversions").with(as(w.hr())))
                .andExpect(status().isForbidden());

        // a policy: SBV central rate at the period end, for which Core has no rate -> nothing is guessed
        // (platform rates are seen by every tenant: drop any left in the shared test database)
        ADMIN.update("""
                delete from core.exchange_rate where tenant_id = '00000000-0000-0000-0000-000000000000'
                   and from_currency = 'USD' and to_currency = 'VND' and rate_type = 'SBV_CENTRAL'""");
        send(fx, post("/api/v1/payroll/fx-policies"), """
                {"rateType":"SBV_CENTRAL","rateDateRule":"PERIOD_END","validFrom":"2027-01-01"}""")
                .andExpect(status().isCreated());
        send(fx, post("/api/v1/payroll/fx-policies"), """
                {"rateType":"BANK_BUY","rateDateRule":"PAY_DATE","validFrom":"2027-01-01"}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("fx-policy-overlap"));
        send(fx, post("/api/v1/payroll/fx-policies"), """
                {"legalEntityId":"%s","rateType":"NOPE","rateDateRule":"PAY_DATE","validFrom":"2027-01-01"}"""
                .formatted(w.le())).andExpect(status().isUnprocessableContent());
        send(fx, post("/api/v1/payroll/simulations"), """
                {"employmentId":"%s","payPeriodId":"%s","ignoreTimesheet":true}"""
                .formatted(e.employment(), period(w, JAN1)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("fx-rate-missing"));
        // with the SBV rate of 31 January the simulation converts at it
        ADMIN.update("""
                insert into core.exchange_rate (tenant_id, from_currency, to_currency, rate_type, rate_date, rate, source)
                values (?, 'USD', 'VND', 'SBV_CENTRAL', ?, 25000, 'SBV')""", w.tenant(),
                java.sql.Date.valueOf(LocalDate.of(2027, 1, 31)));
        send(fx, post("/api/v1/payroll/simulations"), """
                {"employmentId":"%s","payPeriodId":"%s","ignoreTimesheet":true}"""
                .formatted(e.employment(), period(w, JAN1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.totals.gross").value(25000000))
                .andExpect(jsonPath("$.sources.notes[?(@ =~ /fx: USD.*/)]").exists());
        // recalculated with the configured policy: no default-policy warning any more
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"));
        assertThat(amount(run, e, "BASE_SALARY")).isEqualByComparingTo("25000000");
        assertThat(exceptions(w, run, e)).doesNotContain("FX_DEFAULT_POLICY");
        assertThat(ADMIN.queryForObject("select bool_or(default_policy) from pay.fx_conversion where run_id = ?",
                Boolean.class, run)).isFalse();
    }

    String exceptions(World w, UUID run, Emp e) {
        return ADMIN.queryForObject("select coalesce(exceptions::text, '') from pay.run_employee"
                + " where tenant_id = ? and run_id = ? and employment_id = ?", String.class, w.tenant(), run,
                e.employment());
    }
}
