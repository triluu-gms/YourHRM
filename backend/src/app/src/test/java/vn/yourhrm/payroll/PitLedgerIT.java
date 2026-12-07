package vn.yourhrm.payroll;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.PitLedgerService;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.InsuranceParticipationChanged;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * The PIT ledger (US-PAY-068..073, 083): a frozen run's withholding is the month-cumulative base of the next
 * calculation of the same tax month (BR-PAY-052, the simulation pays January in February), the monthly report and the
 * year-to-date statement, the residency recalculation (US-PAY-071) and the PIT-primary check across legal entities
 * (US-PAY-072). Legal values are BRD §5 examples ({@code [verify-legal]}).
 */
class PitLedgerIT extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final LocalDate FEB1 = LocalDate.of(2027, 2, 1);
    static final String ZERO_SHA = "0".repeat(64);

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    PitLedgerService ledger;

    static void pitLaw(UUID tenant) {
        SimulationIT.law(tenant);
        TestLegalParameters.define(tenant, PayrollLegalKeys.PIT_CASUAL_RATE, new BigDecimal("10"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.PIT_CASUAL_THRESHOLD, new BigDecimal("2000000"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.PIT_CASUAL_MIN_CONTRACT_MONTHS, new BigDecimal("3"));
    }

    void hire(TestUser actor, UUID tenant, UUID le, UUID person, UUID employment, String no) throws Exception {
        SimulationIT.in(actor, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1.minusYears(1), false, "NEW",
                    no, "Trần Thị Thuế", JAN1.minusYears(1), null, null, "EMPLOYEE", null, null, null, null, null,
                    null, null, null, null, null, List.of()));
            for (String type : List.of("SI", "HI", "UI", "OA_OD")) {
                events.publishEvent(new InsuranceParticipationChanged(tenant, le, person, employment,
                        JAN1.minusYears(1), Ids.newId(), type, true, "FIRST_CONTRACT", null, false, null, null,
                        JAN1.minusYears(1), null, "ACTIVE", "HIRE"));
            }
            events.publishEvent(new SalaryChanged(tenant, le, person, employment, JAN1.minusYears(1), "HIRE",
                    Ids.newId(), null, "GROSS", "MONTHLY", new BigDecimal("20000000"), null, List.of(), null, "VND",
                    null, null, null, List.of(), "HIRE", null, JAN1.minusYears(1), null, null, null, null, null,
                    false, null, false));
            return null;
        });
    }

    @Test
    void frozenRunsFeedTheMonthCumulativePitAndTheReports() throws Exception {
        UUID tenant = FIX.tenant("pay-pit-ledger");
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "PAY_PIT", false, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH,
                PayrollPermissions.SIMULATION_RUN, PayrollPermissions.PIT_VIEW);
        TestUser admin = FIX.user(tenant, "pit-admin-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "pit-other-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);
        pitLaw(tenant);

        String g = mvc.perform(post("/api/v1/payroll/pay-groups").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"PIT","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        mvc.perform(post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        UUID period = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                UUID.class, tenant, group, java.sql.Date.valueOf(JAN1));
        UUID person = Ids.newId();
        UUID employment = Ids.newId();
        hire(admin, tenant, le, person, employment, "PIT-" + suffix);

        // an earlier bonus run paid in February: 10,000,000 taxable, 100,000 withheld; frozen at SUBMITTED
        UUID run = ADMIN.queryForObject("""
                insert into pay.payroll_run (tenant_id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, tax_month)
                values (?, 'B-1', ?, ?, ?, '2027-01-01', 'BONUS', '2027-02-01') returning id""", UUID.class,
                tenant, group, period, le);
        UUID snapshot = ADMIN.queryForObject("""
                insert into pay.run_input_snapshot (tenant_id, period_month, run_id, employment_id, calc_seq, payload,
                       payload_sha256, source_versions)
                values (?, '2027-01-01', ?, ?, 1, '{}', ?, '{}') returning id""", UUID.class, tenant, run,
                employment, ZERO_SHA);
        UUID runEmployee = ADMIN.queryForObject("""
                insert into pay.run_employee (tenant_id, run_id, employment_id, person_id, legal_entity_id,
                       period_month, chunk_no, calc_seq, input_snapshot_id)
                values (?, ?, ?, ?, ?, '2027-01-01', 1, 1, ?) returning id""", UUID.class, tenant, run, employment,
                person, le, snapshot);
        CalcResult.Pit bonus = new CalcResult.Pit(FEB1, "RESIDENT", "PROGRESSIVE", null, true,
                new BigDecimal("10000000"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("11000000"), 0,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100000"), BigDecimal.ZERO,
                new BigDecimal("100000"), BigDecimal.ZERO);
        SimulationIT.in(admin, () -> ledger.record(new PitLedgerService.Posting(run, runEmployee, employment, person,
                le, 1L, bonus)));
        // a DRAFT run does not count yet
        simulate(admin, employment, period).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.pit.taxMonth").value("2027-02-01"))
                .andExpect(jsonPath("$.result.pit.alreadyWithheld").value(0));
        submit(tenant, run);

        // the regular January pay (paid in February) is taxed on the month: 30,000,000 - 2,100,000 - 11,000,000
        simulate(admin, employment, period).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.pit.assessable").value(16900000))
                .andExpect(jsonPath("$.result.pit.monthTotal").value(1785000))
                .andExpect(jsonPath("$.result.pit.alreadyWithheld").value(100000))
                .andExpect(jsonPath("$.result.pit.amount").value(1685000))
                .andExpect(jsonPath("$.result.totals.pit").value(1685000))
                .andExpect(jsonPath("$.prior.asAdditionalPayment").value(false))
                .andExpect(jsonPath("$.prior.runs").value(1))
                .andExpect(jsonPath("$.prior.taxableIncome").value(10000000))
                .andExpect(jsonPath("$.prior.pitWithheld").value(100000));


        // US-PAY-083: monthly report and year-to-date statement
        mvc.perform(get("/api/v1/payroll/pit/reports/monthly").param("legalEntityId", le.toString())
                        .param("month", "2027-02-01").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.headcount").value(1))
                .andExpect(jsonPath("$.rows[0].employeeNo").value("PIT-" + suffix))
                .andExpect(jsonPath("$.rows[0].taxable").value(10000000))
                .andExpect(jsonPath("$.rows[0].pit").value(100000))
                .andExpect(jsonPath("$.pit").value(100000));
        mvc.perform(get("/api/v1/payroll/pit/reports/monthly/xlsx").param("legalEntityId", le.toString())
                .param("month", "2027-02-01").with(as(admin))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/payroll/pit/reports/monthly").param("legalEntityId", le.toString())
                .param("month", "2027-02-01").with(as(other))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/payroll/pit/ytd").param("employmentId", employment.toString())
                        .param("taxYear", "2027").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.months.length()").value(1))
                .andExpect(jsonPath("$.months[0].source").value("RUN"))
                .andExpect(jsonPath("$.pit").value(100000));

        // US-PAY-071: becoming non-resident from February: 20% of 10,000,000 instead of 100,000
        mvc.perform(get("/api/v1/payroll/pit/residency-recalculation").param("personId", person.toString())
                        .param("taxYear", "2027").param("residency", "NON_RESIDENT").param("fromMonth", "2027-02-01")
                        .with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.months.length()").value(1))
                .andExpect(jsonPath("$.months[0].recalculated").value(2000000))
                .andExpect(jsonPath("$.difference").value(1900000));

        // US-PAY-072: a second employment in another legal entity, both claiming the family deduction
        UUID employment2 = Ids.newId();
        hire(admin, tenant, le2, person, employment2, "PIT2-" + suffix);
        String claim = "[{\"purpose\":\"PIT_FAMILY_DEDUCTION\",\"from\":\"2026-01-01\",\"to\":null}]";
        ADMIN.update("update pay.employee_pay_profile set primary_purposes = cast(? as jsonb) where person_id = ?",
                claim, person);
        simulate(admin, employment, period).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.exceptions[?(@.code=='pit-primary-duplicate')].severity")
                        .value("ERROR"));
        ADMIN.update("update pay.employee_pay_profile set primary_purposes = '[]' where employment_id = ?",
                employment2);
        simulate(admin, employment2, period(tenant, le2, admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.pit.familyApplied").value(false))
                .andExpect(jsonPath("$.result.exceptions[?(@.code=='pit-primary-duplicate')]").isEmpty());

        // FE-BUG-024: the simulation stands in for the period's REGULAR run, so a frozen REGULAR run of the same
        // period is left out of the month-cumulative base (only the bonus counts) ...
        UUID regular = ADMIN.queryForObject("""
                insert into pay.payroll_run (tenant_id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, tax_month)
                values (?, 'R-1', ?, ?, ?, '2027-01-01', 'REGULAR', '2027-02-01') returning id""", UUID.class,
                tenant, group, period, le);
        UUID regularSnapshot = ADMIN.queryForObject("""
                insert into pay.run_input_snapshot (tenant_id, period_month, run_id, employment_id, calc_seq, payload,
                       payload_sha256, source_versions)
                values (?, '2027-01-01', ?, ?, 1, '{}', ?, '{}') returning id""", UUID.class, tenant, regular,
                employment, ZERO_SHA);
        UUID regularEmployee = ADMIN.queryForObject("""
                insert into pay.run_employee (tenant_id, run_id, employment_id, person_id, legal_entity_id,
                       period_month, chunk_no, calc_seq, input_snapshot_id)
                values (?, ?, ?, ?, ?, '2027-01-01', 1, 1, ?) returning id""", UUID.class, tenant, regular,
                employment, person, le, regularSnapshot);
        CalcResult.Pit pay = new CalcResult.Pit(FEB1, "RESIDENT", "PROGRESSIVE", null, true,
                new BigDecimal("20000000"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("11000000"), 0,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("500000"), BigDecimal.ZERO,
                new BigDecimal("500000"), BigDecimal.ZERO);
        SimulationIT.in(admin, () -> ledger.record(new PitLedgerService.Posting(regular, regularEmployee, employment,
                person, le, 1L, pay)));
        // a REGULAR run is submitted on an attendance version it holds (mirror row; no attendance module here)
        ADMIN.update("""
                insert into pay.run_attendance_version (tenant_id, payroll_run_id, att_period_id, att_result_id,
                       result_version, hold_status, att_hold_id, hold_acquired_at)
                values (?, ?, ?, ?, 1, 'ACTIVE', ?, now())""", tenant, regular, Ids.newId(), Ids.newId(), Ids.newId());
        submit(tenant, regular);
        simulate(admin, employment, period).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.pit.alreadyWithheld").value(100000))
                .andExpect(jsonPath("$.prior.runs").value(1));
        // ... unless it is simulated as a payment on top of it
        mvc.perform(post("/api/v1/payroll/simulations").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"employmentId":"%s","payPeriodId":"%s","asAdditionalPayment":true}"""
                                .formatted(employment, period)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.pit.alreadyWithheld").value(600000))
                .andExpect(jsonPath("$.prior.asAdditionalPayment").value(true))
                .andExpect(jsonPath("$.prior.runs").value(2))
                .andExpect(jsonPath("$.prior.taxableIncome").value(30000000));
    }

    /** Moves a run DRAFT → CALCULATED → SUBMITTED with the stamps a submitted run carries (test stand-in). */
    static void submit(UUID tenant, UUID run) {
        UUID pack = Ids.newId();
        UUID config = ADMIN.queryForObject("""
                insert into pay.run_config_snapshot (tenant_id, config_sha256, legal_pack_id, legal_pack_version,
                       config_version, payload)
                values (?, encode(sha256(convert_to(?, 'UTF8')), 'hex'), ?, 1, 'test', '{}') returning id""",
                UUID.class, tenant, run.toString(), pack);
        ADMIN.update("""
                update pay.payroll_run set calc_phase = 'DONE', status = 'CALCULATED', calc_mode = 'FINAL',
                       config_snapshot_id = ?, legal_pack_id = ?, people_watermark = now(), code_version = 'test'
                 where id = ?""", config, pack, run);
        ADMIN.update("update pay.payroll_run set status = 'SUBMITTED', submitted_at = now() where id = ?", run);
    }

    UUID period(UUID tenant, UUID le, TestUser admin) throws Exception {
        String g = mvc.perform(post("/api/v1/payroll/pay-groups").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"PIT2","nameVi":"Chi nhánh","legalEntityId":"%s","payDay":5,
                                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        mvc.perform(post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        return ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                UUID.class, tenant, group, java.sql.Date.valueOf(JAN1));
    }

    org.springframework.test.web.servlet.ResultActions simulate(TestUser user, UUID employment, UUID period)
            throws Exception {
        return mvc.perform(post("/api/v1/payroll/simulations").with(as(user)).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"employmentId":"%s","payPeriodId":"%s"}""".formatted(employment, period)));
    }
}
