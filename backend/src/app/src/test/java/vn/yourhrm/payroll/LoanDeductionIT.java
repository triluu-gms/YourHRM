package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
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
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.InsuranceParticipationChanged;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Loans and deduction orders (US-PAY-089..092; BR-PAY-091..093): a loan approved through the Core workflow, a court
 * order, both recovered by the kernel in priority order through the simulation (net 17,460,000 on 20,000,000 gross),
 * the recording of an approved run and its reversal, early repayment, the balance API (IF-PAY-P-09), the damage cap
 * and the data scope. Legal values are BRD §5 examples ({@code [verify-legal]}).
 */
class LoanDeductionIT extends IntegrationTest {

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
        UUID role = FIX.role(tenant, "PAY_LOAN", false, perms);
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
    void loansAndOrdersAreApprovedRecoveredRecordedAndReversed() throws Exception {
        World w = world("pay-loans");
        // a loan of 6,000,000 in 3 instalments from January, approved through Core's workflow
        String created = body(call(w.admin(), "/api/v1/payroll/loans", """
                {"employmentId":"%s","loanType":"LOAN","principal":6000000,"installmentCount":3,
                 "startMonth":"2027-01-01","note":"Vay mua xe"}""".formatted(w.employment()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.schedule.length()").value(3))
                .andExpect(jsonPath("$.schedule[2].principal").value(2000000)));
        UUID loan = UUID.fromString(JsonPath.read(created, "$.id"));
        call(w.admin(), "/api/v1/payroll/loans/" + loan + "/submit?version=0", "")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        decide(w.approver(), loan, "APPROVE");
        mvc.perform(get("/api/v1/payroll/loans/" + loan).with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.transactions[0].type").value("DISBURSEMENT"));
        // outside the data scope: unknown
        mvc.perform(get("/api/v1/payroll/loans/" + loan).with(as(w.other()))).andExpect(status().isNotFound());

        // a court order of 15,000,000 a month: recovered before the loan
        String order = body(call(w.admin(), "/api/v1/payroll/deduction-orders", """
                {"employmentId":"%s","orderType":"COURT_ORDER","componentCode":"KT_THI_HANH_AN",
                 "amountType":"FIXED","amount":15000000,"totalAmount":15000000,"fromMonth":"2027-01-01",
                 "sourceType":"COURT","referenceNo":"12/2026/QĐ-THA"}""".formatted(w.employment()))
                .andExpect(status().isCreated()));
        UUID orderId = UUID.fromString(JsonPath.read(order, "$.order.id"));

        // net 17,460,000: court 15,000,000, loan 2,000,000 due but only 2,460,000 left -> 2,000,000 recovered
        String sim = body(call(w.admin(), "/api/v1/payroll/simulations", """
                {"employmentId":"%s","payPeriodId":"%s"}""".formatted(w.employment(), w.period()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.lines[?(@.code=='KT_THI_HANH_AN')].amount").value(15000000))
                .andExpect(jsonPath("$.result.lines[?(@.code=='LOAN_RECOVERY')].amount").value(2000000))
                .andExpect(jsonPath("$.result.totals.net").value(460000)));
        assertThat(JsonPath.<List<Object>>read(sim, "$.result.recoveries")).hasSize(2);

        // the run lifecycle records what the approved run recovered: here the loan was short by 500,000
        List<Recovery> january = List.of(
                new Recovery(orderId.toString(), "ORDER", "COURT_ORDER", "KT_THI_HANH_AN",
                        new BigDecimal("15000000"), new BigDecimal("15000000"), BigDecimal.ZERO, null),
                new Recovery(loan.toString(), "LOAN", "LOAN", "LOAN_RECOVERY", new BigDecimal("2000000"),
                        new BigDecimal("1500000"), new BigDecimal("500000"), "NET_INSUFFICIENT"));
        UUID run = approvedRun(w);
        SimulationIT.in(w.admin(), () -> {
            recoveries.recordApproved(run, w.employment(), JAN1, JAN1.plusDays(30), january);
            recoveries.recordApproved(run, w.employment(), JAN1, JAN1.plusDays(30), january); // idempotent
            return null;
        });
        Map<String, Object> l = ADMIN.queryForMap("select status, outstanding_amount from pay.loan where id = ?", loan);
        assertThat((BigDecimal) l.get("outstanding_amount")).isEqualByComparingTo("4500000");
        assertThat(ADMIN.queryForList("""
                select status from pay.loan_schedule where loan_id = ? order by installment_no""", String.class, loan))
                .containsExactly("PARTIAL", "SCHEDULED", "SCHEDULED");
        Map<String, Object> o = ADMIN.queryForMap("""
                select status, recovered_amount, carried_amount from pay.deduction_order where id = ?""", orderId);
        assertThat(o.get("status")).isEqualTo("COMPLETED");
        assertThat(ADMIN.queryForObject("select count(*) from pay.deduction_recovery where run_id = ?",
                Integer.class, run)).isEqualTo(1);

        // February: the carried 500,000 of January + 2,000,000; the completed order no longer
        LoanBalances.Summary s = SimulationIT.in(w.admin(), () -> balances.outstanding(w.employment()));
        assertThat(s.totalOutstanding()).isEqualByComparingTo("4500000");
        assertThat(s.loans().getFirst().nextDueMonth()).isEqualTo(JAN1);
        assertThat(s.loans().getFirst().nextInstalment()).isEqualByComparingTo("500000");

        // unlock: everything taken back
        SimulationIT.in(w.admin(), () -> {
            recoveries.reverseRun(run);
            recoveries.reverseRun(run);
            return null;
        });
        assertThat(ADMIN.queryForObject("select outstanding_amount from pay.loan where id = ?", BigDecimal.class,
                loan)).isEqualByComparingTo("6000000");
        assertThat(ADMIN.queryForMap("select status, recovered_amount from pay.deduction_order where id = ?",
                orderId)).containsEntry("status", "ACTIVE");
        assertThat(ADMIN.queryForList("""
                select status from pay.loan_schedule where loan_id = ? order by installment_no""", String.class, loan))
                .containsExactly("SCHEDULED", "SCHEDULED", "SCHEDULED");

        // early repayment shortens the plan from its end; balance API for People's checklist
        call(w.admin(), "/api/v1/payroll/loans/" + loan + "/repayments", """
                {"amount":2500000,"date":"2027-01-20"}""").andExpect(status().isOk())
                .andExpect(jsonPath("$.outstanding").value(3500000))
                .andExpect(jsonPath("$.schedule[2].status").value("DEDUCTED"))
                .andExpect(jsonPath("$.schedule[1].status").value("PARTIAL"));
        mvc.perform(get("/api/v1/payroll/loans/balance").param("employmentId", w.employment().toString())
                        .with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalOutstanding").value(3500000));

        // pause: nothing due in the period, the order still is
        String paused = body(call(w.admin(), "/api/v1/payroll/loans/" + loan + "/pause", """
                {"fromMonth":"2027-01-01","reason":"Nghỉ thai sản"}""").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAUSED")));
        call(w.admin(), "/api/v1/payroll/simulations", """
                {"employmentId":"%s","payPeriodId":"%s"}""".formatted(w.employment(), w.period()))
                .andExpect(jsonPath("$.result.lines[?(@.code=='LOAN_RECOVERY')]").isEmpty());
        int v = JsonPath.read(paused, "$.version");
        call(w.admin(), "/api/v1/payroll/loans/" + loan + "/resume", """
                {"fromMonth":"2027-03-01","version":%d}""".formatted(v)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.schedule[0].dueMonth").value("2027-03-01"))
                .andExpect(jsonPath("$.schedule[1].dueMonth").value("2027-04-01"));
    }

    @Test
    void damageCompensationIsCappedByTheLegalParameter() throws Exception {
        World w = world("pay-damage");
        String damage = """
                {"employmentId":"%s","orderType":"DAMAGE_COMPENSATION","componentCode":"BOI_THUONG",
                 "amount":8000000,"totalAmount":20000000,"fromMonth":"2027-01-01"%s}""";
        call(w.admin(), "/api/v1/payroll/deduction-orders", damage.formatted(w.employment(), ""))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("legal-parameter-missing"));
        TestLegalParameters.define(w.tenant(), PayrollLegalKeys.DEDUCTION_DAMAGE_CAP_PCT, new BigDecimal("30"));
        call(w.admin(), "/api/v1/payroll/deduction-orders", damage.formatted(w.employment(), ",\"capPct\":40"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("cap-above-legal"));
        call(w.admin(), "/api/v1/payroll/deduction-orders", damage.formatted(w.employment(), ""))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.order.capPct").value(30));
        // 30% of 17,460,000 = 5,238,000; the rest is carried (exception for the report)
        call(w.admin(), "/api/v1/payroll/simulations", """
                {"employmentId":"%s","payPeriodId":"%s"}""".formatted(w.employment(), w.period()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.lines[?(@.code=='BOI_THUONG')].amount").value(5238000))
                .andExpect(jsonPath("$.result.recoveries[0].carried").value(2762000))
                .andExpect(jsonPath("$.result.recoveries[0].reason").value("CAP"))
                .andExpect(jsonPath("$.result.exceptions[?(@.code=='deduction-carried-forward')]").isNotEmpty());
        // outside the scope
        call(w.other(), "/api/v1/payroll/deduction-orders", damage.formatted(w.employment(), ""))
                .andExpect(status().isNotFound());
    }
}
