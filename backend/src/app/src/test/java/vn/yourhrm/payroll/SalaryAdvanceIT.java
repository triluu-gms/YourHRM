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
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-PAY-090 (Dev4 pay-p2) through the REST API as {@code yhrm_app_pay}: salary advance requests capped at 50 % of
 * the agreed salary of the deduction month (less the other live advances), approved through the loan workflow into a
 * SALARY_ADVANCE loan of one instalment due in that month, paid outside payroll or by a variable input of the
 * OFFCYCLE run, rejected (the loan is cancelled), cancelled after approval (input cancelled, loan settled), and the
 * data scope (other legal entity = 404).
 */
class SalaryAdvanceIT extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);

    @Autowired
    ApplicationEventPublisher events;

    @Test
    void advancesCappedApprovedPaidRecoveredAndCancelled() throws Exception {
        UUID tenant = FIX.tenant("pay-advance");
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "PAY_ADV", false, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH, PayrollPermissions.LOAN_VIEW,
                PayrollPermissions.ADVANCE_VIEW, PayrollPermissions.ADVANCE_UPDATE);
        UUID approverRole = FIX.role(tenant, "HR_ADMIN", false, PayrollPermissions.LOAN_VIEW);
        TestUser admin = FIX.user(tenant, "adv-admin-" + suffix + "@test.local");
        TestUser approver = FIX.user(tenant, "adv-approver-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "adv-other-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(approver, approverRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);
        SimulationIT.law(tenant);
        String g = call(admin, "/api/v1/payroll/pay-groups", """
                {"code":"ADV","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        call(admin, "/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate", "{}")
                .andExpect(status().isOk());
        UUID person = Ids.newId();
        UUID employment = Ids.newId();
        SimulationIT.in(admin, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1.minusYears(1), false,
                    "NEW", "T-" + suffix, "Phạm Tạm Ứng", JAN1.minusYears(1), null, null, "EMPLOYEE", null, null,
                    null, null, null, null, null, null, null, null, List.of()));
            events.publishEvent(new SalaryChanged(tenant, le, person, employment, JAN1.minusYears(1), "HIRE",
                    Ids.newId(), null, "GROSS", "MONTHLY", new BigDecimal("20000000"), null, List.of(), null, "VND",
                    null, null, null, List.of(), "HIRE", null, JAN1.minusYears(1), null, null, null, null, null,
                    false, null, false));
            return null;
        });
        ADMIN.update("""
                insert into pay.pay_group_assignment (tenant_id, employment_id, pay_group_id, legal_entity_id,
                       valid_from, source, reason_code)
                select ?, ?, ?, ?, '2026-01-01', 'MANUAL', 'IT'
                 where not exists (select 1 from pay.pay_group_assignment where tenant_id = ? and employment_id = ?)""",
                tenant, employment, group, le, tenant, employment);
        ADMIN.update("""
                insert into pay.salary_component (tenant_id, code, name, component_type)
                values (?, 'ADVANCE_PAY', 'Chi tạm ứng lương', 'EARNING')""", tenant);

        mvc.perform(get("/api/v1/payroll/advances/cap").with(as(admin)).param("employmentId", employment.toString())
                        .param("deductionMonth", "2027-01-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.cap").value(10000000))
                .andExpect(jsonPath("$.available").value(10000000));

        // 1. outside payroll: requested, approved through the loan workflow, paid
        String a1 = call(admin, "/api/v1/payroll/advances", """
                {"employmentId":"%s","deductionMonth":"2027-01-01","amount":6000000,"reason":"việc gia đình"}"""
                .formatted(employment)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.payChannel").value("OUTSIDE_PAYROLL"))
                .andExpect(jsonPath("$.capAmount").value(10000000))
                .andExpect(jsonPath("$.loanStatus").value("PENDING_APPROVAL"))
                .andReturn().getResponse().getContentAsString();
        UUID adv1 = UUID.fromString(JsonPath.read(a1, "$.id"));
        UUID loan1 = UUID.fromString(JsonPath.read(a1, "$.loanId"));
        Map<String, Object> loan = ADMIN.queryForMap("""
                select l.loan_type, s.due_month, s.principal_amount as amount from pay.loan l
                  join pay.loan_schedule s on s.tenant_id = l.tenant_id and s.loan_id = l.id where l.id = ?""", loan1);
        assertThat(loan).containsEntry("loan_type", "SALARY_ADVANCE");
        assertThat(loan.get("due_month").toString()).isEqualTo("2027-01-01");
        assertThat((BigDecimal) loan.get("amount")).isEqualByComparingTo("6000000");

        call(admin, "/api/v1/payroll/advances", """
                {"employmentId":"%s","deductionMonth":"2027-01-01","amount":5000000}""".formatted(employment))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("advance-over-cap"));
        call(admin, "/api/v1/payroll/advances", """
                {"employmentId":"%s","deductionMonth":"2027-01-01","amount":1000.5}""".formatted(employment))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-amount"));

        decide(approver, loan1, "APPROVE");
        mvc.perform(get("/api/v1/payroll/advances/" + adv1).with(as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.loanStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.outstanding").value(6000000));
        call(admin, "/api/v1/payroll/advances/" + adv1 + "/paid", "{\"paidAt\":\"2026-12-24\",\"version\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.paidAt").value("2026-12-24"));

        // 2. by the OFFCYCLE run: approved into a variable input of ADVANCE_PAY; then cancelled
        String a2 = call(admin, "/api/v1/payroll/advances", """
                {"employmentId":"%s","deductionMonth":"2027-01-01","amount":3000000,"payChannel":"ADVANCE_RUN"}"""
                .formatted(employment)).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        UUID adv2 = UUID.fromString(JsonPath.read(a2, "$.id"));
        UUID loan2 = UUID.fromString(JsonPath.read(a2, "$.loanId"));
        decide(approver, loan2, "APPROVE");
        String v2 = mvc.perform(get("/api/v1/payroll/advances/" + adv2).with(as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andReturn().getResponse().getContentAsString();
        UUID input = UUID.fromString(JsonPath.read(v2, "$.variableInputId"));
        assertThat(ADMIN.queryForMap("select target_run_type, amount, source_type, status from pay.variable_input"
                + " where id = ?", input)).containsEntry("target_run_type", "OFFCYCLE")
                .containsEntry("source_type", "ADVANCE_REQUEST").containsEntry("status", "ACTIVE");
        // PAY-P2-27: the tenant's ADVANCE_PAY (no version) was taken over as the system component, PIT / SI off
        assertThat(ADMIN.queryForMap("""
                select c.is_system, v.pit_treatment, v.is_si_basis from pay.salary_component c
                  join pay.component_version v on v.tenant_id = c.tenant_id and v.component_id = c.id
                 where c.tenant_id = ? and c.code = 'ADVANCE_PAY' and v.status = 'ACTIVE'""", tenant))
                .containsEntry("is_system", true).containsEntry("pit_treatment", "EXEMPT")
                .containsEntry("is_si_basis", false);
        call(admin, "/api/v1/payroll/advances/" + adv2 + "/cancel", "{\"reason\":\"không cần nữa\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.loanStatus").value("SETTLED"));
        assertThat(ADMIN.queryForObject("select status from pay.variable_input where id = ?", String.class, input))
                .isEqualTo("CANCELLED");

        // 3. rejected: the loan is cancelled, the cap is free again
        String a3 = call(admin, "/api/v1/payroll/advances", """
                {"employmentId":"%s","deductionMonth":"2027-01-01","amount":4000000}""".formatted(employment))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID adv3 = UUID.fromString(JsonPath.read(a3, "$.id"));
        decide(approver, UUID.fromString(JsonPath.read(a3, "$.loanId")), "REJECT");
        mvc.perform(get("/api/v1/payroll/advances/" + adv3).with(as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.loanStatus").value("CANCELLED"));
        mvc.perform(get("/api/v1/payroll/advances/cap").with(as(admin)).param("employmentId", employment.toString())
                        .param("deductionMonth", "2027-01-01"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available").value(4000000));

        // scope
        mvc.perform(get("/api/v1/payroll/advances/" + adv1).with(as(other))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/payroll/advances").with(as(admin)).param("legalEntityId", le.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
    }

    ResultActions call(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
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
}
