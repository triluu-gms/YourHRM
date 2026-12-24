package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.attendance.api.AttendancePeriodClosed;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.EmploymentEvents.InsuranceParticipationChanged;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * The payroll run lifecycle (EP-PAY-04, US-PAY-027..041) through the REST API as {@code yhrm_app_pay}: create,
 * snapshot-first calculation, exception and change reports, replay, submit with the T&amp;A close hold, approval in
 * Core's workflow (two steps), reject / withdraw, payment and closing, unlock with a second approver, cancel and
 * delete. T&amp;A's closed period and result are inserted directly (the result is published to Payroll with
 * {@code att.AttendancePeriodClosed}); legal values are BRD §5 examples ({@code [verify-legal]}).
 */
class PayrollRunIT extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final LocalDate JAN31 = LocalDate.of(2027, 1, 31);
    static final String BASE = "/api/v1/payroll/runs";

    @Autowired
    ApplicationEventPublisher events;

    record World(UUID tenant, UUID le, UUID group, UUID period, UUID person, UUID employment, UUID attPeriod,
            UUID attResult, TestUser pay, TestUser hr, TestUser owner, TestUser otherLe) {
    }

    World world(String slug) throws Exception {
        return world(slug, 0);
    }

    /** @param extra further employees of the pay group (26 worked days, 15,000,000 GROSS each) */
    World world(String slug, int extra) throws Exception {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        String[] payPerms = {PayrollPermissions.PAYGROUP_VIEW, PayrollPermissions.PAYGROUP_UPDATE,
                PayrollPermissions.CALENDAR_PUBLISH, PayrollPermissions.RUN_VIEW, PayrollPermissions.RUN_UPDATE,
                PayrollPermissions.RUN_SUBMIT, PayrollPermissions.RUN_UNLOCK, PayrollPermissions.RUN_PAY,
                PayrollPermissions.PIT_VIEW, PayrollPermissions.SI_VIEW};
        UUID payRole = FIX.role(tenant, "PAY_RUN", false, payPerms);
        TestUser pay = FIX.user(tenant, "run-pay-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "run-other-" + suffix + "@test.local");
        FIX.assign(pay, payRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, payRole, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);
        List<String> hrCodes = new ArrayList<>(FIX.allCorePermissions());
        hrCodes.add(PayrollPermissions.RUN_VIEW);
        UUID hrRole = FIX.role(tenant, "HR_ADMIN", false, hrCodes.toArray(String[]::new));
        TestUser hr = FIX.user(tenant, "run-hr-" + suffix + "@test.local");
        FIX.assign(hr, hrRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser owner = FIX.owner(tenant);
        PitLedgerIT.pitLaw(tenant);

        String g = mvc.perform(post("/api/v1/payroll/pay-groups").with(as(pay))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"RUN","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        mvc.perform(post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate").with(as(pay))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        UUID period = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                UUID.class, tenant, group, java.sql.Date.valueOf(JAN1));

        UUID person = Ids.newId();
        UUID employment = Ids.newId();
        hire(tenant, le, group, pay, person, employment, "R-" + suffix, "20000000");
        List<UUID> all = new ArrayList<>(List.of(employment));
        for (int i = 0; i < extra; i++) {
            UUID e = Ids.newId();
            hire(tenant, le, group, pay, Ids.newId(), e, "R" + i + "-" + suffix, "15000000");
            all.add(e);
        }

        // T&A: the January period closed with version 1 (26 worked days), published to Payroll
        UUID attPeriod = Ids.newId();
        UUID attResult = Ids.newId();
        String sha = "a".repeat(64);
        ADMIN.execute("""
                insert into att.attendance_period (tenant_id, id, legal_entity_id, pay_group_id, pay_period_id,
                       period_start, period_end, status, current_version, closed_at)
                values ('%1$s', '%2$s', '%3$s', '%4$s', '%5$s', '2027-01-01', '2027-01-31', 'CLOSED', 1, now());
                insert into att.attendance_result (tenant_id, id, period_id, period_start, result_version,
                       att_date_from, att_date_to, checksum_sha256)
                values ('%1$s', '%6$s', '%2$s', '2027-01-01', 1, '2027-01-01', '2027-01-31', '%7$s');
                %9$s""".formatted(tenant, attPeriod, le, group, period, attResult, sha, employment, lines(tenant,
                attResult, le, all)));
        SimulationIT.in(pay, () -> {
            events.publishEvent(new AttendancePeriodClosed(tenant, le, attPeriod, group, JAN1, JAN31, attResult, 1,
                    "PERIOD", null, "CLOSE", sha, 1, 0));
            return null;
        });
        return new World(tenant, le, group, period, person, employment, attPeriod, attResult, pay, hr, owner, other);
    }

    void hire(UUID tenant, UUID le, UUID group, TestUser actor, UUID person, UUID employment, String no,
            String base) throws Exception {
        SimulationIT.in(actor, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1.minusYears(1), false, "NEW",
                    no, "Lê Thị Lương", JAN1.minusYears(1), null, null, "EMPLOYEE", null, null, null, null,
                    null, null, null, null, null, null, List.of()));
            for (String type : List.of("SI", "HI", "UI", "OA_OD")) {
                events.publishEvent(new InsuranceParticipationChanged(tenant, le, person, employment,
                        JAN1.minusYears(1), Ids.newId(), type, true, "FIRST_CONTRACT", null, false, null, null,
                        JAN1.minusYears(1), null, "ACTIVE", "HIRE"));
            }
            events.publishEvent(salary(tenant, le, person, employment, base));
            return null;
        });
        ADMIN.update("""
                insert into pay.pay_group_assignment (tenant_id, employment_id, pay_group_id, legal_entity_id,
                       valid_from, source)
                values (?, ?, ?, ?, '2026-01-01', 'RULE')""", tenant, employment, group, le);
    }

    static String lines(UUID tenant, UUID result, UUID le, List<UUID> employments) {
        StringBuilder sql = new StringBuilder("""
                insert into att.attendance_result_line (tenant_id, result_id, period_start, employment_id, segment_from,
                       segment_to, legal_entity_id, category_code, quantity, unit) values """);
        for (int i = 0; i < employments.size(); i++) {
            sql.append(i == 0 ? "" : ", ").append("('%s', '%s', '2027-01-01', '%s', '2027-01-01', '2027-01-31', '%s',"
                    .formatted(tenant, result, employments.get(i), le)).append(" 'WORKED_DAYS', 26, 'DAY')");
        }
        return sql.toString();
    }

    static SalaryChanged salary(UUID tenant, UUID le, UUID person, UUID employment, String base) {
        return new SalaryChanged(tenant, le, person, employment, JAN1.minusYears(1), "HIRE", Ids.newId(), null,
                "GROSS", "MONTHLY", new BigDecimal(base), null, List.of(), null, "VND", null, null, null, List.of(),
                "HIRE", null, JAN1.minusYears(1), null, null, null, null, null, false, null, false);
    }

    ResultActions postJson(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    UUID create(World w, String type) throws Exception {
        String body = postJson(w.pay(), BASE, """
                {"payGroupId":"%s","payPeriodId":"%s","runType":"%s"}""".formatted(w.group(), w.period(), type))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    ResultActions calculate(World w, UUID run) throws Exception {
        return postJson(w.pay(), BASE + "/" + run + "/calculate", "");
    }

    void decide(TestUser approver, UUID subjectId, String action) throws Exception {
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subjectId);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"" + action + "\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
    }

    static String runStatus(UUID run) {
        return ADMIN.queryForObject("select status from pay.payroll_run where id = ?", String.class, run);
    }

    static String holdStatus(UUID run) {
        return ADMIN.queryForObject("""
                select string_agg(hold_status, ',' order by created_at) from pay.run_attendance_version
                 where payroll_run_id = ? and superseded_at is null""", String.class, run);
    }

    @Test
    void aRegularRunIsCalculatedSubmittedApprovedPaidAndClosed() throws Exception {
        World w = world("pay-run-lifecycle");
        UUID run = create(w, "REGULAR");
        mvc.perform(get(BASE + "/" + run).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.runNo").value("RUN-202701-REGULAR-1"))
                .andExpect(jsonPath("$.taxMonth").value("2027-02-01"));
        postJson(w.pay(), BASE, """
                {"payGroupId":"%s","payPeriodId":"%s","runType":"REGULAR"}""".formatted(w.group(), w.period()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("run-exists"));
        mvc.perform(get(BASE + "/" + run).with(as(w.otherLe()))).andExpect(status().isNotFound());

        // US-PAY-029/030: snapshot first, then the results; 26 of 26 days at 20,000,000
        calculate(w, run).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CALCULATED"))
                .andExpect(jsonPath("$.calcMode").value("FINAL"))
                .andExpect(jsonPath("$.calcPhase").value("DONE"))
                .andExpect(jsonPath("$.calcSeq").value(1))
                .andExpect(jsonPath("$.codeVersion").isNotEmpty())
                .andExpect(jsonPath("$.totals.headcount").value(1))
                .andExpect(jsonPath("$.totals.gross").value(20000000))
                .andExpect(jsonPath("$.totals.net").value(17460000))
                .andExpect(jsonPath("$.attendance[0].holdStatus").value("NONE"))
                .andExpect(jsonPath("$.attendance[0].resultVersion").value(1));
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.run_input_snapshot where run_id = ? and calc_seq = 1""", Integer.class, run))
                .isOne();
        assertThat(ADMIN.queryForObject("""
                select pit_amount from pay.pit_withholding where run_id = ?""", BigDecimal.class, run))
                .isEqualByComparingTo("440000");
        mvc.perform(get(BASE + "/" + run + "/employees/" + w.employment()).with(as(w.pay())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employee.net").value(17460000))
                .andExpect(jsonPath("$.lines[?(@.componentCode=='BASE_SALARY')].amount").value(20000000.0))
                // FE-BUG-019: system components carry their names, not the code
                .andExpect(jsonPath("$.lines[?(@.componentCode=='BASE_SALARY')].componentName")
                        .value("Lương cơ bản theo ngày công"))
                .andExpect(jsonPath("$.contributions[?(@.type=='SI')].employee").value(1600000))
                .andExpect(jsonPath("$.sources.attResultVersion").value(1));
        // US-PAY-031/033: warnings only (no bank account known)
        mvc.perform(get(BASE + "/" + run + "/exceptions").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.blocking").value(false))
                .andExpect(jsonPath("$.employees[?(@.code=='BANK_MISSING')].severity").value("WARN"));
        // US-PAY-041: the sealed snapshot replays to the same result
        postJson(w.pay(), BASE + "/" + run + "/reproduce", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.checked").value(1)).andExpect(jsonPath("$.matched").value(1));

        // US-PAY-032: a salary change after the calculation blocks the submit until recalculated
        SimulationIT.in(w.pay(), () -> {
            events.publishEvent(salary(w.tenant(), w.le(), w.person(), w.employment(), "22000000"));
            return null;
        });
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("inputs-changed"));
        // FE-BUG-003: BANK_MISSING follows People's ACTIVE salary accounts (the bank file's source), so an
        // account activated in People clears it on the recalculation (this world has People's events only, so the
        // person row is added here)
        ADMIN.update("""
                insert into hr.person (tenant_id, id, family_name, given_name, full_name)
                values (?, ?, 'Nguyễn', 'A', 'Nguyễn A')""", w.tenant(), w.person());
        ADMIN.update("""
                insert into hr.bank_account (tenant_id, person_id, bank_code, account_no_enc, account_no_bidx,
                       account_no_last4, holder_name, split_type, valid_from, status)
                values (?, ?, 'VCB', '\\x00'::bytea, '\\x01'::bytea, '6789', 'NGUYEN VAN A', 'REMAINDER',
                        date '2000-01-01', 'ACTIVE')""", w.tenant(), w.person());
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.calcSeq").value(2))
                .andExpect(jsonPath("$.inputsChanged").value(false))
                .andExpect(jsonPath("$.totals.gross").value(22000000));
        mvc.perform(get(BASE + "/" + run + "/exceptions").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.employees[?(@.code=='BANK_MISSING')]").isEmpty())
                .andExpect(jsonPath("$.employees[?(@.code=='BANK_ACCOUNTS_ABOVE_LIMIT')]").isEmpty());
        mvc.perform(get(BASE + "/" + run + "/changes").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.componentCode=='BASE_SALARY')].kind").value("CHANGED"))
                .andExpect(jsonPath("$[?(@.componentCode=='BASE_SALARY')].delta").value(2000000.0));
        // PAY-P2-25 (BR-PAY-111): 3 active salary accounts in People exceed the split-pay limit of 2: BLOCK on the
        // employee (Payroll does not choose); closing the extra one clears it
        for (String last4 : List.of("1111", "2222")) {
            ADMIN.update("""
                    insert into hr.bank_account (tenant_id, person_id, bank_code, account_no_enc, account_no_bidx,
                           account_no_last4, holder_name, split_type, split_value, valid_from, status)
                    values (?, ?, 'VCB', '\\x00'::bytea, ?::bytea, ?, 'NGUYEN VAN A', 'PERCENT', 10,
                            date '2000-01-01', 'ACTIVE')""", w.tenant(), w.person(), "\\x" + last4, last4);
        }
        calculate(w, run).andExpect(status().isOk());
        mvc.perform(get(BASE + "/" + run + "/exceptions").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.blocking").value(true))
                .andExpect(jsonPath("$.employees[?(@.code=='BANK_ACCOUNTS_ABOVE_LIMIT')].severity").value("BLOCK"));
        ADMIN.update("update hr.bank_account set status = 'CLOSED' where tenant_id = ? and account_no_last4 = '2222'",
                w.tenant());
        calculate(w, run).andExpect(status().isOk());
        mvc.perform(get(BASE + "/" + run + "/exceptions").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.employees[?(@.code=='BANK_ACCOUNTS_ABOVE_LIMIT')]").isEmpty());

        // US-PAY-034/035: submit acquires the close hold; results freeze
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.approvalVersion").value(1))
                .andExpect(jsonPath("$.workflowInstanceId").isNotEmpty());
        assertThat(holdStatus(run)).isEqualTo("ACTIVE");
        assertThat(ADMIN.queryForObject("""
                select status from att.attendance_result_hold where payroll_run_id = ?""", String.class, run))
                .isEqualTo("ACTIVE");
        assertThatThrownBy(() -> ADMIN.update("update pay.run_employee set net_amount = 1 where run_id = ?", run))
                .hasMessageContaining("immutable");
        calculate(w, run).andExpect(status().isConflict());

        // approval: C&B review (HR_ADMIN), then the tenant owner
        decide(w.hr(), run, "APPROVE");
        assertThat(runStatus(run)).isEqualTo("SUBMITTED");
        decide(w.owner(), run, "APPROVE");
        mvc.perform(get(BASE + "/" + run).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.approvedBy").value(w.owner().userId().toString()));
        assertThat(holdStatus(run)).isEqualTo("CONSUMED");
        assertThat(ADMIN.queryForObject("select status from att.attendance_period where id = ?", String.class,
                w.attPeriod())).isEqualTo("LOCKED");
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.si_contribution where run_id = ? and source = 'RUN'""", Integer.class, run))
                .isGreaterThanOrEqualTo(4);
        assertThat(ADMIN.queryForObject("""
                select amount from pay.ytd_balance where run_id = ? and balance_code = 'GROSS'""", BigDecimal.class,
                run)).isEqualByComparingTo("22000000");
        assertThat(ADMIN.queryForList("""
                select payload ->> 'status' from pay.outbox_event
                 where aggregate_id = ? and event_type = 'pay.PayrollRunStatusChanged' order by created_at, id""",
                String.class, run)).containsSubsequence("DRAFT", "CALCULATED", "SUBMITTED", "APPROVED");

        // US-PAY-040: paid, then closed
        postJson(w.pay(), BASE + "/" + run + "/paid", "{\"paidOn\":\"2027-02-05\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID"));
        postJson(w.pay(), BASE + "/" + run + "/unlock-requests", "{\"reason\":\"late\"}")
                .andExpect(status().isConflict());
        postJson(w.pay(), BASE + "/" + run + "/close", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"));
        postJson(w.pay(), BASE + "/" + run + "/reproduce", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(1));
    }

    /**
     * BR-PAY-022/024, BR-PPL-051 (decision PPL-Q1): a probation % still in force after the probation end of the
     * employee's signed contract (People's read API) is a run exception (WARN by default).
     */
    @Test
    void aProbationPercentageAfterTheProbationEndIsARunWarning() throws Exception {
        World base = world("pay-run-probation");
        // a payroll user who also reads People's employee API (location, contract, probation end) in its scope
        UUID payRole = ADMIN.queryForObject("select id from core.role where tenant_id = ? and code = 'PAY_RUN'",
                UUID.class, base.tenant());
        UUID viewRole = FIX.role(base.tenant(), "HR_VIEW", false, PeoplePermissions.EMPLOYEE_VIEW);
        TestUser payHr = FIX.user(base.tenant(), "run-payhr-" + base.tenant().toString().substring(24) + "@test.local");
        FIX.assign(payHr, payRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(payHr, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        World w = new World(base.tenant(), base.le(), base.group(), base.period(), base.person(), base.employment(),
                base.attPeriod(), base.attResult(), payHr, base.hr(), base.owner(), base.otherLe());
        TestFixtures.OrgUnit unit = FIX.orgUnit(w.tenant(), "PRB", null, w.le(), null, TestFixtures.EPOCH, null);
        Employee e = new PeopleFixtures(ADMIN, FIX).employee(w.tenant(), w.le(), unit, "Đỗ", "Thử",
                JAN1.minusYears(1));
        // signed contract from 1 Dec 2026 with a 30-day probation: last probation day 30 Dec 2026
        ADMIN.update("""
                insert into hr.contract (tenant_id, employment_id, contract_no, contract_type_code, definite_seq,
                       sign_date, start_date, end_date, probation_days, probation_pay_pct, status)
                values (?, ?, ?, 'DEFINITE', 1, date '2026-12-01', date '2026-12-01', date '2028-11-30', 30, 85,
                        'ACTIVE')""", w.tenant(), e.employmentId(), "PRB-" + w.tenant().toString().substring(24));
        hire(w.tenant(), w.le(), w.group(), w.pay(), e.personId(), e.employmentId(), "P-"
                + w.tenant().toString().substring(24), "20000000");
        // the salary version still carries the probation % for the whole of January (no 100 % version)
        ADMIN.update("update pay.ext_hr_salary set probation_pct = 85 where employment_id = ?", e.employmentId());

        UUID run = create(w, "REGULAR");
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"));
        String report = mvc.perform(get(BASE + "/" + run + "/exceptions").with(as(w.pay())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.blocking").value(false))
                .andReturn().getResponse().getContentAsString();
        List<String> flagged = JsonPath.read(report, "$.employees[?(@.code=='PROBATION_PAY_AFTER_END')].employmentId");
        assertThat(flagged).containsExactly(e.employmentId().toString());
        List<String> severity = JsonPath.read(report, "$.employees[?(@.code=='PROBATION_PAY_AFTER_END')].severity");
        assertThat(severity).containsExactly("WARN");
    }

    /** BR-PAY-084 (P21-01): the nightly job reconciles run states with T&amp;A holds and reports drifts only. */
    @Test
    void theNightlyJobReconcilesRunsWithAttendanceHolds() throws Exception {
        World w = world("pay-run-nightly");
        UUID jobRole = FIX.role(w.tenant(), "PAY_JOB", false, PayrollPermissions.JOB_VIEW,
                PayrollPermissions.JOB_RUN);
        TestUser ops = FIX.user(w.tenant(), "run-job-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(ops, jobRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(w.otherLe(), jobRole, "LEGAL_ENTITY", List.of(w.le()), true, TestFixtures.EPOCH, null);
        String job = "/api/v1/payroll/jobs";

        UUID run = create(w, "REGULAR");
        calculate(w, run).andExpect(status().isOk());
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isOk());

        // tenant-wide scope only
        postJson(w.otherLe(), job + "/nightly/run", "").andExpect(status().isForbidden());
        postJson(w.pay(), job + "/nightly/run", "").andExpect(status().isForbidden());

        // in step: no incident
        postJson(ops, job + "/nightly/run", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("OK"))
                .andExpect(jsonPath("$.trigger").value("MANUAL"))
                .andExpect(jsonPath("$.steps[0].step").value("HOLD_RECONCILIATION"))
                .andExpect(jsonPath("$.steps[0].incidents.length()").value(0))
                .andExpect(jsonPath("$.steps[1].step").value("RESULT_ARCHIVE"))
                .andExpect(jsonPath("$.steps[2].step").value("RETENTION_REVIEW"));

        // T&A lost the hold of the SUBMITTED run: reported, nothing repaired
        ADMIN.update("""
                update att.attendance_result_hold set status = 'RELEASED', release_reason = 'WITHDRAWN',
                       released_at = now() where payroll_run_id = ?""", run);
        String body = postJson(ops, job + "/nightly/run", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("INCIDENTS"))
                .andExpect(jsonPath("$.incidentCount").value(1))
                .andExpect(jsonPath("$.steps[0].incidents[0].code").value("ATT_HOLD_MISSING"))
                .andExpect(jsonPath("$.steps[0].incidents[0].runId").value(run.toString()))
                .andExpect(jsonPath("$.steps[0].incidents[0].resultVersion").value(1))
                .andReturn().getResponse().getContentAsString();
        assertThat(holdStatus(run)).isEqualTo("ACTIVE");
        assertThat(runStatus(run)).isEqualTo("SUBMITTED");
        UUID reportId = UUID.fromString(JsonPath.read(body, "$.id"));
        mvc.perform(get(job + "/reports").with(as(ops))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(reportId.toString()))
                .andExpect(jsonPath("$[0].outcome").value("INCIDENTS"))
                .andExpect(jsonPath("$[0].incidentCount").value(1));
        mvc.perform(get(job + "/reports/" + reportId).with(as(ops))).andExpect(status().isOk())
                .andExpect(jsonPath("$.triggerType").value("MANUAL"))
                .andExpect(jsonPath("$.steps[0].step").value("HOLD_RECONCILIATION"))
                .andExpect(jsonPath("$.steps[0].incidents[0].code").value("ATT_HOLD_MISSING"));
        mvc.perform(get(job + "/reports").with(as(w.otherLe()))).andExpect(status().isForbidden());
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification n where n.tenant_id = ? and n.event_code = ?""",
                Integer.class, w.tenant(), "pay.PayrollJobIncidents")).isPositive();

        // the hold is back (the T&A guard bypassed for the test); approval locks the period
        ADMIN.execute("""
                set session_replication_role = replica;
                update att.attendance_result_hold set status = 'ACTIVE', release_reason = null, released_at = null
                 where payroll_run_id = '%s';
                set session_replication_role = origin""".formatted(run));
        decide(w.hr(), run, "APPROVE");
        decide(w.owner(), run, "APPROVE");
        assertThat(runStatus(run)).isEqualTo("APPROVED");
        postJson(ops, job + "/nightly/run", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("OK"));

        // an approved run whose attendance version T&A no longer has LOCKED
        ADMIN.execute("""
                set session_replication_role = replica;
                update att.attendance_result set status = 'PUBLISHED' where id = '%s';
                set session_replication_role = origin""".formatted(w.attResult()));
        postJson(ops, job + "/nightly/run", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("INCIDENTS"))
                .andExpect(jsonPath("$.steps[0].incidents[0].code").value("PERIOD_NOT_LOCKED"));
    }

    @Test
    void rejectWithdrawUnlockCancelAndDelete() throws Exception {
        World w = world("pay-run-unlock");
        UUID run = create(w, "REGULAR");
        calculate(w, run).andExpect(status().isOk());

        // rejected: the hold goes back to T&A
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isOk());
        decide(w.hr(), run, "REJECT");
        assertThat(runStatus(run)).isEqualTo("REJECTED");
        assertThat(holdStatus(run)).isEqualTo("RELEASED");
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.attendance_result_hold where payroll_run_id = ? and status = 'ACTIVE'""",
                Integer.class, run)).isZero();

        // recalculated, submitted, withdrawn by Payroll
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"))
                .andExpect(jsonPath("$.attendance.length()").value(2));
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isOk());
        postJson(w.pay(), BASE + "/" + run + "/withdraw", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CALCULATED"));
        assertThat(holdStatus(run)).isEqualTo("RELEASED");

        // T&A asks to reopen while held: Payroll releases, the run is stale until recalculated
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalVersion").value(3));
        postJson(w.pay(), BASE + "/" + run + "/release-hold", "{\"reason\":\"badge fix\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.stale").value(true));
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isConflict());
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.stale").value(false));

        // approved, then unlocked with a second approver
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isOk());
        decide(w.hr(), run, "APPROVE");
        decide(w.owner(), run, "APPROVE");
        assertThat(runStatus(run)).isEqualTo("APPROVED");
        postJson(w.pay(), BASE + "/" + run + "/cancel", "{\"reason\":\"no\"}").andExpect(status().isConflict());
        String req = postJson(w.pay(), BASE + "/" + run + "/unlock-requests", "{\"reason\":\"wrong OT\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        UUID requestId = UUID.fromString(JsonPath.read(req, "$.id"));
        postJson(w.pay(), BASE + "/" + run + "/unlock-requests", "{\"reason\":\"again\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("unlock-pending"));
        decide(w.owner(), requestId, "APPROVE");
        mvc.perform(get(BASE + "/" + run).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UNLOCKED"))
                .andExpect(jsonPath("$.unlockSeq").value(1));
        mvc.perform(get(BASE + "/" + run + "/unlock-requests").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("APPLIED"))
                .andExpect(jsonPath("$[0].decidedBy").value(w.owner().userId().toString()));
        assertThat(ADMIN.queryForObject("select count(*) from pay.run_result_history where run_id = ?",
                Integer.class, run)).isOne();
        assertThat(ADMIN.queryForObject("select count(*) from pay.ytd_balance where run_id = ?", Integer.class,
                run)).isZero();
        assertThat(ADMIN.queryForObject("select status from att.attendance_period where id = ?", String.class,
                w.attPeriod())).isEqualTo("CLOSED");
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"));

        // a COMPARISON run is never approvable; it is cancelled with a reason
        UUID comparison = create(w, "COMPARISON");
        calculate(w, comparison).andExpect(status().isOk()).andExpect(jsonPath("$.calcMode").value("PROVISIONAL"));
        postJson(w.pay(), BASE + "/" + comparison + "/submit", "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("run-not-approvable"));
        postJson(w.pay(), BASE + "/" + comparison + "/cancel", "{\"reason\":\" \"}")
                .andExpect(status().isUnprocessableContent());
        postJson(w.pay(), BASE + "/" + comparison + "/cancel", "{\"reason\":\"parallel run done\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));

        // a DRAFT run is deleted; nobody is paid by an off-cycle run without inputs
        UUID offcycle = create(w, "OFFCYCLE");
        calculate(w, offcycle).andExpect(status().isOk()).andExpect(jsonPath("$.totals.headcount").value(0));
        mvc.perform(delete(BASE + "/" + offcycle).with(as(w.pay()))).andExpect(status().isConflict());
        UUID draft = create(w, "BONUS");
        mvc.perform(delete(BASE + "/" + draft).with(as(w.pay()))).andExpect(status().isNoContent());
        assertThat(ADMIN.queryForObject("select count(*) from pay.payroll_run where id = ?", Integer.class, draft))
                .isZero();
        mvc.perform(get(BASE).param("payGroupId", w.group().toString()).with(as(w.pay())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
        mvc.perform(get(BASE).param("payGroupId", w.group().toString()).with(as(w.otherLe())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    /**
     * US-PAY-042 (measurement, not the 10k-employee NFR-PAY-001 benchmark): a pay group of 151 employees is snapshotted,
     * calculated, submitted and replayed; the timings are logged and only a generous bound is asserted.
     */
    @Test
    void aLargerRunIsCalculatedAndReplayedInBoundedTime() throws Exception {
        World w = world("pay-run-volume", 150);
        UUID run = create(w, "REGULAR");
        long t0 = System.nanoTime();
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"))
                .andExpect(jsonPath("$.totals.headcount").value(151))
                .andExpect(jsonPath("$.chunkCount").value(1))
                .andExpect(jsonPath("$.chunksDone").value(1));
        long calcMs = (System.nanoTime() - t0) / 1_000_000;
        long t1 = System.nanoTime();
        postJson(w.pay(), BASE + "/" + run + "/reproduce", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(151));
        long replayMs = (System.nanoTime() - t1) / 1_000_000;
        long t2 = System.nanoTime();
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.calcSeq").value(2));
        long recalcMs = (System.nanoTime() - t2) / 1_000_000;
        System.out.printf("US-PAY-042: 151 employees calculated in %d ms (%d ms/employee), replayed in %d ms,"
                + " recalculated in %d ms%n", calcMs, calcMs / 151, replayMs, recalcMs);
        assertThat(ADMIN.queryForObject("select count(*) from pay.run_calc_change where run_id = ?", Integer.class,
                run)).isZero();
        assertThat(calcMs).isLessThan(120_000);
        postJson(w.pay(), BASE + "/" + run + "/submit", "").andExpect(status().isOk());
    }
}
