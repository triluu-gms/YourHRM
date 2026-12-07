package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import vn.yourhrm.core.api.DocumentOwnerResolver;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.PostgresTestDatabase;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-PAY-109 (BR-PAY-120, decisions P19-01..04): per-employee pay data outside a run follows the confidential pay
 * group of the employment. Employee A is assigned to the confidential group EXEC; B stays in the ordinary group. A C&amp;B
 * user with the legal-entity permissions but not named on EXEC gets 404 for A's records and does not see them in lists;
 * a named user sees them; A sees their own data on ESS and keeps access to their own documents.
 */
class ConfidentialScopeIT extends PayoutTestBase {

    static final String[] CB_PERMS = {PayrollPermissions.RUN_VIEW, PayrollPermissions.RUN_UPDATE,
            PayrollPermissions.SETTLEMENT_VIEW, PayrollPermissions.SI_VIEW, PayrollPermissions.PIT_VIEW,
            PayrollPermissions.LOAN_VIEW, PayrollPermissions.PAYGROUP_VIEW, PayrollPermissions.PAYGROUP_ASSIGN};

    @Autowired
    ApplicationContext context;

    @Test
    void confidentialEmployeesArePerEmployeeHiddenOutsideRuns() throws Exception {
        World w = world("pay-conf-scope");
        UUID t = w.tenant();
        Employee a = w.emps().get(0).employee();
        Employee b = w.emps().get(1).employee();
        UUID exec = ADMIN.queryForObject("""
                insert into pay.pay_group (tenant_id, code, name, legal_entity_id, pay_day, std_day_method,
                       std_day_value, is_confidential)
                values (?, 'EXEC', 'Ban điều hành', ?, 5, 'FIXED_DAYS', 26, true) returning id""", UUID.class, t,
                w.le());
        assign(t, a, exec, w.le());
        assign(t, b, w.group(), w.le());

        TestUser named = PPL.userWith(t, "TENANT", List.of(), CB_PERMS);
        TestUser notNamed = PPL.userWith(t, "TENANT", List.of(), CB_PERMS);
        ADMIN.update("insert into pay.pay_group_access (tenant_id, pay_group_id, user_account_id) values (?, ?, ?)",
                t, exec, named.userId());
        TestUser self = PPL.userWith(t, "SELF", List.of(), PayrollPermissions.LOAN_SELF, PayrollPermissions.PIT_SELF);
        PPL.link(self, a);

        // records of A (confidential) and B (ordinary)
        UUID caseA = retroCase(w, a);
        UUID caseB = retroCase(w, b);
        UUID settlementA = settlement(t, a, w.le());
        UUID settlementB = settlement(t, b, w.le());
        for (Employee e : List.of(a, b)) {
            ADMIN.update("""
                    insert into pay.si_contribution (tenant_id, employment_id, person_id, legal_entity_id,
                           contribution_month, insurance_type, source, status, import_job_id)
                    values (?, ?, ?, ?, '2026-12-01', 'SI', 'OPENING', 'CONTRIBUTE', ?)""", t, e.employmentId(),
                    e.personId(), w.le(), Ids.newId());
        }
        var c = PostgresTestDatabase.container();
        JdbcTemplate raw = new JdbcTemplate(new SingleConnectionDataSource(c.getJdbcUrl(), c.getUsername(),
                c.getPassword(), true));
        raw.execute("set session_replication_role = replica"); // the PIT rows of the already approved run
        pit(raw, w, 0);
        pit(raw, w, 1);
        UUID loanA = loan(t, a, w.le(), "LN-A");
        UUID loanB = loan(t, b, w.le(), "LN-B");

        // retro cases and report
        assertThat(ids(notNamed, "/api/v1/payroll/retro/cases?legalEntityId=" + w.le(), "$[*].id"))
                .contains(caseB.toString()).doesNotContain(caseA.toString());
        assertThat(ids(named, "/api/v1/payroll/retro/cases?legalEntityId=" + w.le(), "$[*].id"))
                .contains(caseA.toString(), caseB.toString());
        assertThat(ids(notNamed, "/api/v1/payroll/retro/report?legalEntityId=" + w.le(), "$[*].employmentId"))
                .contains(b.employmentId().toString()).doesNotContain(a.employmentId().toString());
        assertThat(ids(named, "/api/v1/payroll/retro/report?legalEntityId=" + w.le(), "$[*].employmentId"))
                .contains(a.employmentId().toString());
        postJson(notNamed, "/api/v1/payroll/retro/cases/" + caseA + "/cancel", "{\"reason\":\"x\"}")
                .andExpect(status().isNotFound());

        // final settlements
        assertThat(ids(notNamed, "/api/v1/payroll/final-settlements?legalEntityId=" + w.le(), "$[*].id"))
                .contains(settlementB.toString()).doesNotContain(settlementA.toString());
        mvc.perform(get("/api/v1/payroll/final-settlements/" + settlementA).with(as(notNamed)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/payroll/final-settlements/" + settlementA).with(as(named)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/payroll/final-settlements/" + settlementB).with(as(notNamed)))
                .andExpect(status().isOk());

        // SI history
        mvc.perform(get("/api/v1/payroll/si-contributions").param("employmentId", a.employmentId().toString())
                .with(as(notNamed))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/payroll/si-contributions").param("employmentId", a.employmentId().toString())
                .with(as(named))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/payroll/si-contributions").param("employmentId", b.employmentId().toString())
                .with(as(notNamed))).andExpect(status().isOk());

        // PIT: year-to-date and the monthly report
        String ytdA = "/api/v1/payroll/pit/ytd?taxYear=2027&employmentId=" + a.employmentId();
        mvc.perform(get(ytdA).with(as(notNamed))).andExpect(status().isNotFound());
        mvc.perform(get(ytdA).with(as(named))).andExpect(status().isOk());
        String monthly = "/api/v1/payroll/pit/reports/monthly?month=2027-01-01&legalEntityId=" + w.le();
        assertThat(ids(notNamed, monthly, "$.rows[*].employmentId")).contains(b.employmentId().toString())
                .doesNotContain(a.employmentId().toString());
        assertThat(ids(named, monthly, "$.rows[*].employmentId")).contains(a.employmentId().toString(),
                b.employmentId().toString());

        // loans
        mvc.perform(get("/api/v1/payroll/loans/" + loanA).with(as(notNamed))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/payroll/loans/" + loanA).with(as(named))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/payroll/loans/" + loanB).with(as(notNamed))).andExpect(status().isOk());
        assertThat(ids(notNamed, "/api/v1/payroll/loans?legalEntityId=" + w.le(), "$[*].id"))
                .contains(loanB.toString()).doesNotContain(loanA.toString());
        mvc.perform(get("/api/v1/payroll/loans/balance").param("employmentId", a.employmentId().toString())
                .with(as(notNamed))).andExpect(status().isNotFound());

        // moving A out of the confidential group by hand needs to see A
        String move = """
                {"employmentId":"%s","payGroupId":"%s","validFrom":"2027-03-01","reasonCode":"TRANSFER"}"""
                .formatted(a.employmentId(), w.group());
        postJson(notNamed, "/api/v1/payroll/pay-group-assignments", move).andExpect(status().isNotFound());

        // ESS: A sees their own loans and PIT whatever the group
        assertThat(ids(self, "/api/v1/payroll/ess/loans?employmentId=" + a.employmentId(), "$[*].id"))
                .contains(loanA.toString());
        mvc.perform(get("/api/v1/payroll/pit/ess/income-summary").param("employmentId", a.employmentId().toString())
                .param("taxYear", "2027").with(as(self))).andExpect(status().isOk());

        // documents (Core asks the owner resolver): hidden for the non-named user, the employee keeps them
        DocumentOwnerResolver settlements = context.getBeansOfType(DocumentOwnerResolver.class).values().stream()
                .filter(r -> r.ownerEntityTypes().contains("pay.final_settlement")).findFirst().orElseThrow();
        assertThat(target(notNamed, settlements, settlementA)).isEmpty();
        assertThat(target(named, settlements, settlementA)).isPresent();
        assertThat(target(self, settlements, settlementA)).isPresent();
        assertThat(target(notNamed, settlements, settlementB)).isPresent();
    }

    Optional<AuthorizationTarget> target(TestUser u, DocumentOwnerResolver r, UUID id) throws Exception {
        return SimulationIT.in(u, () -> r.target("pay.final_settlement", id));
    }

    List<String> ids(TestUser u, String path, String json) throws Exception {
        String body = mvc.perform(get(path).with(as(u))).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        return JsonPath.read(body, json);
    }

    static void assign(UUID t, Employee e, UUID group, UUID le) {
        ADMIN.update("""
                insert into pay.pay_group_assignment (tenant_id, employment_id, pay_group_id, legal_entity_id,
                       valid_from, source)
                values (?, ?, ?, ?, '2025-01-01', 'RULE')""", t, e.employmentId(), group, le);
    }

    static UUID retroCase(World w, Employee e) {
        UUID id = ADMIN.queryForObject("""
                insert into pay.retro_case (tenant_id, employment_id, person_id, legal_entity_id, origin_run_id,
                       origin_pay_period_id, origin_period_month, causes)
                values (?, ?, ?, ?, ?, ?, '2027-01-01', array['SALARY']) returning id""", UUID.class, w.tenant(),
                e.employmentId(), e.personId(), w.le(), w.run(), w.period());
        UUID component = ADMIN.queryForObject("""
                select id from pay.salary_component where tenant_id = ? and code = 'BASE_SALARY'""", UUID.class,
                w.tenant());
        ADMIN.update("""
                insert into pay.retro_item (tenant_id, employment_id, legal_entity_id, origin_period_month,
                       origin_run_id, component_id, component_code, original_amount, recalculated_amount,
                       delta_amount, cause, retro_case_id)
                values (?, ?, ?, '2027-01-01', ?, ?, 'BASE_SALARY', 1000000, 1500000, 500000, 'SALARY', ?)""",
                w.tenant(), e.employmentId(), w.le(), w.run(), component, id);
        return id;
    }

    static UUID settlement(UUID t, Employee e, UUID le) {
        return ADMIN.queryForObject("""
                insert into pay.final_settlement (tenant_id, employment_id, person_id, legal_entity_id,
                       termination_date, reason_code, deadline_date)
                values (?, ?, ?, ?, '2027-02-15', 'RESIGNATION', '2027-03-05') returning id""", UUID.class, t,
                e.employmentId(), e.personId(), le);
    }

    static UUID loan(UUID t, Employee e, UUID le, String no) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into pay.loan (tenant_id, id, employment_id, legal_entity_id, loan_no, loan_type,
                       principal_amount, outstanding_amount, installment_count, start_month, status)
                values (?, ?, ?, ?, ?, 'LOAN', 6000000, 5000000, 6, '2027-03-01', 'ACTIVE')""", t, id,
                e.employmentId(), le, no);
        return id;
    }

    static void pit(JdbcTemplate raw, World w, int i) {
        Emp e = w.emps().get(i);
        raw.update("""
                insert into pay.pit_withholding (tenant_id, run_id, run_employee_id, employment_id, person_id,
                       legal_entity_id, tax_month, residency, method, is_family_deduction_applied,
                       gross_taxable_amount, si_deduction_amount, self_deduction_amount, dependant_count,
                       dependant_deduction_amount, assessable_amount, pit_month_total, pit_amount, legal_pack_version)
                values (?, ?, ?, ?, ?, ?, '2027-01-01', 'RESIDENT', 'PROGRESSIVE', true, ?, ?, 11000000, 0, 0, 0,
                        ?, ?, 1)""", w.tenant(), w.run(), e.runEmployeeId(), e.employee().employmentId(),
                e.employee().personId(), w.le(), e.lines().get("BASE_SALARY"), e.lines().get("SI_EE"),
                e.lines().get("PIT"), e.lines().get("PIT"));
    }
}
