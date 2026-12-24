package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.LoanBalances;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.loan.RecoveryLedger;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Recovery;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.InsuranceParticipationChanged;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-PAY-091 P2 (Dev4 pay-p2): an interest-bearing loan (reducing balance, 12 %/year), its interest schedule and
 * information benefit against a benchmark rate, the interest recovered as a line of its own before the instalment,
 * recorded by the approved run and taken back on unlock; terms frozen once approved; data scope.
 */
class LoanInterestIT extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    RecoveryLedger recoveries;

    @Autowired
    LoanBalances balances;

    record World(UUID tenant, UUID le, UUID employment, UUID group, UUID period, TestUser admin, TestUser approver,
            TestUser other) {
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        String[] perms = {PayrollPermissions.PAYGROUP_VIEW, PayrollPermissions.PAYGROUP_UPDATE,
                PayrollPermissions.CALENDAR_PUBLISH, PayrollPermissions.SIMULATION_RUN, PayrollPermissions.LOAN_VIEW,
                PayrollPermissions.LOAN_UPDATE, PayrollPermissions.DEDUCTION_VIEW,
                PayrollPermissions.DEDUCTION_UPDATE};
        UUID role = FIX.role(tenant, "PAY_LOAN_I", false, perms);
        UUID approverRole = FIX.role(tenant, "HR_ADMIN", false, PayrollPermissions.LOAN_VIEW);
        TestUser admin = FIX.user(tenant, "loan-admin-" + suffix + "@test.local");
        TestUser approver = FIX.user(tenant, "loan-approver-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "loan-other-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(approver, approverRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);
        SimulationIT.law(tenant);

        String g = mvc.perform(post("/api/v1/payroll/pay-groups").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"LOAN","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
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
        SimulationIT.in(admin, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1.minusYears(1), false,
                    "NEW", "L-" + suffix, "Trần Thị Vay", JAN1.minusYears(1), null, null, "EMPLOYEE", null, null,
                    null, null, null, null, null, null, null, null, List.of()));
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
        ADMIN.update("""
                insert into pay.salary_component (tenant_id, code, name, component_type)
                values (?, 'KT_THI_HANH_AN', 'Khấu trừ thi hành án', 'DEDUCTION'),
                       (?, 'BOI_THUONG', 'Bồi thường thiệt hại', 'DEDUCTION')""", tenant, tenant);
        return new World(tenant, le, employment, group, period, admin, approver, other);
    }

    ResultActions call(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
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

    UUID approvedRun(World w) {
        String payload = "{\"format\":\"it\"}";
        UUID snapshot = Ids.newId();
        ADMIN.update("""
                insert into pay.run_config_snapshot (tenant_id, id, config_sha256, legal_pack_id, legal_pack_version,
                       config_version, payload)
                values (?, ?, ?, ?, 1, 'it', cast(? as jsonb))""", w.tenant(), snapshot,
                CanonicalJson.sha256Hex(payload + snapshot), Ids.newId(), payload);
        UUID run = Ids.newId();
        ADMIN.update("""
                insert into pay.payroll_run (tenant_id, id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, calc_mode, status, calc_phase, tax_month, config_snapshot_id,
                       legal_pack_id, legal_pack_version, override_version, config_version, code_version,
                       people_watermark, submitted_at, approved_at)
                values (?, ?, ?, ?, ?, ?, '2027-01-01', 'REGULAR', 'FINAL', 'APPROVED', 'DONE', '2027-01-01', ?, ?, 1,
                        0, 'it', 'it', now(), now(), now())""",
                w.tenant(), run, "R-" + run.toString().substring(24), w.group(), w.period(), w.le(), snapshot,
                Ids.newId());
        return run;
    }

    @Test
    void interestIsScheduledRecoveredApartRecordedAndReversed() throws Exception {
        World w = world("pay-loan-interest");
        ADMIN.update("insert into pay.salary_component (tenant_id, code, name, component_type) values (?, 'LAI_VAY',"
                + " 'Lãi khoản vay', 'DEDUCTION')", w.tenant());
        UUID loan = UUID.fromString(JsonPath.read(body(call(w.admin(), "/api/v1/payroll/loans", """
                {"employmentId":"%s","loanType":"LOAN","principal":12000000,"installmentCount":4,
                 "startMonth":"2027-01-01"}""".formatted(w.employment())).andExpect(status().isCreated())), "$.id"));

        // 12 %/year on the reducing balance, benchmark 18 %: benefit for information [verify-legal]
        mvc.perform(put("/api/v1/payroll/loans/" + loan + "/interest").with(as(w.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"method":"REDUCING","annualRatePct":12,"benchmarkRatePct":18,"componentCode":"LAI_VAY"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalInterest").value(300000))
                .andExpect(jsonPath("$.totalBenefit").value(150000))
                .andExpect(jsonPath("$.schedule[0].interest").value(120000))
                .andExpect(jsonPath("$.schedule[3].interest").value(30000));
        mvc.perform(put("/api/v1/payroll/loans/" + loan + "/interest").with(as(w.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"method":"ANNUITY","annualRatePct":12,"componentCode":"LAI_VAY"}"""))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-interest-method"));
        call(w.admin(), "/api/v1/payroll/loans/" + loan + "/submit?version=0", "").andExpect(status().isOk());
        decide(w.approver(), loan, "APPROVE");
        // terms are frozen once the loan is approved
        mvc.perform(put("/api/v1/payroll/loans/" + loan + "/interest").with(as(w.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"method":"FLAT","annualRatePct":6,"componentCode":"LAI_VAY"}"""))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/v1/payroll/loans/" + loan + "/interest").with(as(w.other())))
                .andExpect(status().isNotFound());

        // January: instalment 3,000,000 and interest 120,000 on separate lines
        call(w.admin(), "/api/v1/payroll/simulations", """
                {"employmentId":"%s","payPeriodId":"%s"}""".formatted(w.employment(), w.period()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.lines[?(@.code=='LAI_VAY')].amount").value(120000))
                .andExpect(jsonPath("$.result.lines[?(@.code=='LOAN_RECOVERY')].amount").value(3000000));

        UUID run = approvedRun(w);
        List<Recovery> january = List.of(
                new Recovery(loan.toString(), "LOAN_INTEREST", "LOAN", "LAI_VAY", new BigDecimal("120000"),
                        new BigDecimal("120000"), BigDecimal.ZERO, null),
                new Recovery(loan.toString(), "LOAN", "LOAN", "LOAN_RECOVERY", new BigDecimal("3000000"),
                        new BigDecimal("3000000"), BigDecimal.ZERO, null));
        SimulationIT.in(w.admin(), () -> {
            recoveries.recordApproved(run, w.employment(), JAN1, JAN1.plusDays(30), january);
            recoveries.recordApproved(run, w.employment(), JAN1, JAN1.plusDays(30), january); // idempotent
            return null;
        });
        assertThat(ADMIN.queryForObject("select outstanding_amount from pay.loan where id = ?", BigDecimal.class,
                loan)).isEqualByComparingTo("9000000");
        mvc.perform(get("/api/v1/payroll/loans/" + loan + "/interest").with(as(w.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paidInterest").value(120000))
                .andExpect(jsonPath("$.openInterest").value(180000))
                .andExpect(jsonPath("$.schedule[0].status").value("PAID"))
                .andExpect(jsonPath("$.transactions.length()").value(1));

        SimulationIT.in(w.admin(), () -> {
            recoveries.reverseRun(run);
            return null;
        });
        assertThat(ADMIN.queryForList("select status from pay.loan_interest_schedule where loan_id = ?"
                + " order by installment_no", String.class, loan)).containsOnly("SCHEDULED");
        assertThat(ADMIN.queryForList("select txn_type from pay.loan_interest_txn where loan_id = ?"
                + " order by created_at, id", String.class, loan)).containsExactly("PAYROLL", "REVERSAL");

        // PAY-P2-28: a partial early repayment of the REDUCING loan is spread over the 4 open instalments
        // (3,000,000 -> 750,000 each) and the interest due after January is recomputed on the new open principal:
        // February 2,250,000 x 1 % = 22,500, March 15,000, April 7,500 (benefit at 6 %: 11,250 / 7,500 / 3,750);
        // January (the repayment month) keeps its 120,000
        call(w.admin(), "/api/v1/payroll/loans/" + loan + "/repayments", """
                {"amount":9000000,"date":"2027-01-20"}""").andExpect(status().isOk());
        assertThat(ADMIN.queryForList("select principal_amount - deducted_amount from pay.loan_schedule"
                + " where loan_id = ? order by installment_no", BigDecimal.class, loan))
                .usingElementComparator(BigDecimal::compareTo).containsExactly(new BigDecimal("750000"),
                        new BigDecimal("750000"), new BigDecimal("750000"), new BigDecimal("750000"));
        mvc.perform(get("/api/v1/payroll/loans/" + loan + "/interest").with(as(w.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.schedule[0].interest").value(120000))
                .andExpect(jsonPath("$.schedule[1].interest").value(22500))
                .andExpect(jsonPath("$.schedule[2].interest").value(15000))
                .andExpect(jsonPath("$.schedule[3].interest").value(7500))
                .andExpect(jsonPath("$.schedule[1].benefit").value(11250))
                .andExpect(jsonPath("$.totalInterest").value(165000))
                .andExpect(jsonPath("$.reschedules.length()").value(1))
                .andExpect(jsonPath("$.reschedules[0].reason").value("PREPAYMENT"))
                .andExpect(jsonPath("$.reschedules[0].fromMonth").value("2027-02-01"))
                .andExpect(jsonPath("$.reschedules[0].interestBefore").value(180000))
                .andExpect(jsonPath("$.reschedules[0].interestAfter").value(45000));
        call(w.admin(), "/api/v1/payroll/simulations", """
                {"employmentId":"%s","payPeriodId":"%s"}""".formatted(w.employment(), w.period()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.lines[?(@.code=='LAI_VAY')].amount").value(120000))
                .andExpect(jsonPath("$.result.lines[?(@.code=='LOAN_RECOVERY')].amount").value(750000));

        // repaying the rest settles the loan: the later instalments lose their interest
        call(w.admin(), "/api/v1/payroll/loans/" + loan + "/repayments", """
                {"amount":3000000,"date":"2027-01-25"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SETTLED"));
        mvc.perform(get("/api/v1/payroll/loans/" + loan + "/interest").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reschedules.length()").value(1));
    }
}
