package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-PAY-070/077 phase-2 part (R2-14, Payroll P2 Dev2): a 13th-month rule computes the eligibility list of a bonus year
 * (full year, prorated leaver, excluded category), applies it as BONUS variable inputs of a pay period, keeps what was
 * applied on recomputation, and pays the prorated 13th month in a leaver's final settlement.
 */
class BonusRuleIT extends RunWorldSupport {

    static final String RULES = "/api/v1/payroll/bonus-rules";

    TestUser bonusAdmin(World w) {
        UUID role = FIX.role(w.tenant(), "PAY_BONUS", false, PayrollPermissions.BONUS_RULE_VIEW,
                PayrollPermissions.BONUS_RULE_UPDATE, PayrollPermissions.INPUT_VIEW, PayrollPermissions.INPUT_UPDATE,
                PayrollPermissions.PAYGROUP_VIEW);
        TestUser u = FIX.user(w.tenant(), "pay-bonus-" + w.tenant() + "@test.local");
        FIX.assign(u, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return u;
    }

    void thirteenthComponent(World w) throws Exception {
        UUID c = id(postJson(w.pay(), "/api/v1/payroll/components", """
                {"code":"THIRTEENTH_MONTH","nameVi":"Lương tháng 13","type":"EARNING"}""")
                .andExpect(status().isCreated()));
        UUID v = id(postJson(w.pay(), "/api/v1/payroll/components/" + c + "/versions", """
                {"validFrom":"2026-01-01","calcMethod":"MANUAL","payslipGroup":"THU_NHAP","displayOrder":10}""")
                .andExpect(status().isCreated()));
        postJson(w.pay(), "/api/v1/payroll/components/" + c + "/versions/" + v + "/activate",
                "{\"version\":0,\"closeOpenEnded\":false}").andExpect(status().isOk());
    }

    UUID rule(TestUser admin, String code, String leaver, boolean settlement) throws Exception {
        return id(postJson(admin, RULES, """
                {"code":"%s","nameVi":"Tháng 13","bonusKind":"THIRTEENTH_MONTH","componentCode":"thirteenth_month",
                 "basisKind":"BASE_SALARY","multiplier":1,"leaverPolicy":"%s","prorationMethod":"MONTHS_WORKED",
                 "excludedWorkerCategories":["intern"],"settlementProrata":%s,"validFrom":"2027-01-01"}"""
                .formatted(code, leaver, settlement)).andExpect(status().isCreated()));
    }

    @Test
    void theEligibilityListIsComputedAppliedAsBonusInputsAndKeptOnRecomputation() throws Exception {
        World w = world("pay-bonus-rule", "20000000", "12000000", "10000000");
        TestUser admin = bonusAdmin(w);
        thirteenthComponent(w);
        postJson(admin, RULES, """
                {"code":"T13_BAD","nameVi":"x","bonusKind":"THIRTEENTH_MONTH","componentCode":"NOPE",
                 "basisKind":"BASE_SALARY","validFrom":"2027-01-01"}""").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("bonus-component-unknown"));
        UUID rule = rule(admin, "T13_2027", "PRORATED", false);

        // employee 1 left on 30 June, employee 2 is an intern
        ADMIN.update("update pay.employee_pay_profile set end_date = '2027-06-30' where employment_id = ?",
                w.emps().get(1).employment());
        ADMIN.update("update pay.employee_pay_profile set worker_category_code = 'INTERN' where employment_id = ?",
                w.emps().get(2).employment());

        String body = postJson(admin, RULES + "/" + rule + "/eligibility", """
                {"year":2027,"referenceDate":"2027-12-31","legalEntityId":"%s"}""".formatted(w.le()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employees").value(3))
                .andExpect(jsonPath("$.eligible").value(2))
                .andExpect(jsonPath("$.totalAmount").value(26000000))
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(body, "$.rows[?(@.employmentId=='%s')].reasonCode"
                .formatted(w.emps().get(0).employment()))).containsExactly("ELIGIBLE");
        assertThat(JsonPath.<List<Double>>read(body, "$.rows[?(@.employmentId=='%s')].amount"
                .formatted(w.emps().get(1).employment()))).containsExactly(6000000.0);
        assertThat(JsonPath.<List<String>>read(body, "$.rows[?(@.employmentId=='%s')].reasonCode"
                .formatted(w.emps().get(2).employment()))).containsExactly("EXCLUDED_CATEGORY");

        UUID dec = period(w, LocalDate.of(2027, 12, 1));
        postJson(admin, RULES + "/" + rule + "/apply", """
                {"year":2027,"legalEntityId":"%s","payPeriodId":"%s"}""".formatted(w.le(), dec))
                .andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(2))
                .andExpect(jsonPath("$.totalAmount").value(26000000));
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.variable_input where pay_period_id = ? and target_run_type = 'BONUS'
                   and source_type = 'BONUS_RULE' and status = 'ACTIVE'""", Integer.class, dec)).isEqualTo(2);
        postJson(admin, RULES + "/" + rule + "/apply", """
                {"year":2027,"legalEntityId":"%s","payPeriodId":"%s"}""".formatted(w.le(), dec))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("bonus-nothing-to-apply"));

        // recomputed: the applied rows stay, the others are recomputed
        postJson(admin, RULES + "/" + rule + "/eligibility", """
                {"year":2027,"legalEntityId":"%s"}""".formatted(w.le())).andExpect(status().isOk())
                .andExpect(jsonPath("$.employees").value(3));
        mvc.perform(get(RULES + "/" + rule + "/eligibility").param("year", "2027")
                        .param("legalEntityId", w.le().toString()).with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.rows[?(@.status=='APPLIED')].employmentId").value(
                        org.hamcrest.Matchers.containsInAnyOrder(w.emps().get(0).employment().toString(),
                                w.emps().get(1).employment().toString())));
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.bonus_eligibility where rule_id = ? and status <> 'SUPERSEDED'""",
                Integer.class, rule)).isEqualTo(3);
        mvc.perform(get(RULES).with(as(w.other()))).andExpect(status().isForbidden());
    }

    @Test
    void theFinalSettlementPaysTheProrated13thMonthWhenTheRuleSaysSo() throws Exception {
        World w = world("pay-bonus-settlement", "24000000");
        TestUser admin = bonusAdmin(w);
        thirteenthComponent(w);
        rule(admin, "T13_SETTLE", "EXCLUDED", true);
        vn.yourhrm.support.TestLegalParameters.define(w.tenant(),
                vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys.FINAL_SETTLEMENT_DEADLINE_WORKING_DAYS,
                new java.math.BigDecimal("14"));
        UUID fs = id(postJson(w.pay(), "/api/v1/payroll/final-settlements", """
                {"employmentId":"%s","terminationDate":"2027-02-15"}""".formatted(w.emp().employment()))
                .andExpect(status().isCreated()));
        LocalDate feb1 = LocalDate.of(2027, 2, 1);
        closeAttendance(w, feb1, 11, null);
        UUID run = id(postJson(w.pay(), BASE, """
                {"payGroupId":"%s","payPeriodId":"%s","runType":"FINAL_SETTLEMENT","finalSettlementId":"%s"}"""
                .formatted(w.group(), period(w, feb1), fs)).andExpect(status().isCreated()));
        calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"));
        // January and 1-15 February (15 days): 2 of 12 months x 24,000,000
        mvc.perform(get(BASE + "/" + run + "/employees/" + w.emp().employment()).with(as(w.pay())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[?(@.componentCode=='THIRTEENTH_MONTH')].amount").value(4000000.0))
                .andExpect(jsonPath("$.lines[?(@.componentCode=='THIRTEENTH_MONTH')].detail")
                        .value("SETTLEMENT:BONUS_RULE"));
        mvc.perform(get("/api/v1/payroll/final-settlements/" + fs).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.code=='THIRTEENTH_MONTH')].source").value("BONUS_RULE"));
    }
}
