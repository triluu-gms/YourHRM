package vn.yourhrm.payroll.internal.infra.run;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the payroll register and variance report of a run (BR-PAY-075, US-PAY-035): the employees of a run with their
 * org unit and cost centre, the amount per component of each employee, the components of the run in line order and
 * the previous approved run of the same pay group. Runs inside the caller's Payroll transaction.
 */
@Component
public class RunRegisterStore {

    /** One employee of the run with the totals of {@code pay.run_employee}. */
    public record Employee(UUID employmentId, String employeeNo, String fullName, UUID legalEntityId, UUID orgUnitId,
            UUID costCentreId, String status, String payBasis, BigDecimal gross, BigDecimal taxable,
            BigDecimal siEmployee, BigDecimal siEmployer, BigDecimal pit, BigDecimal deductions, BigDecimal net,
            BigDecimal employerCost) {
    }

    /** The sum of the result lines of one component for one employee. */
    public record Amount(UUID employmentId, String componentCode, BigDecimal amount) {
    }

    /** A component of the run, in the order of its first result line. */
    public record Column(String code, String name, String type) {
    }

    /** The previous run used as the variance base. */
    public record PreviousRun(UUID id, String runNo, LocalDate periodMonth, String status) {
    }

    private final PayDb db;

    public RunRegisterStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    public List<Employee> employees(UUID runId) {
        return db.jdbc().sql("""
                        select e.employment_id, p.employee_no, p.full_name, e.legal_entity_id, e.org_unit_id,
                               e.cost_centre_id, e.status, e.pay_basis, e.gross_amount, e.taxable_income_amount,
                               e.si_ee_amount, e.si_er_amount, e.pit_amount, e.deduction_amount, e.net_amount,
                               e.employer_cost_amount
                          from pay.run_employee e
                          left join pay.employee_pay_profile p
                            on p.tenant_id = e.tenant_id and p.employment_id = e.employment_id
                         where e.tenant_id = :t and e.run_id = :r
                         order by p.employee_no, e.employment_id""")
                .param("t", tenant()).param("r", runId)
                .query((rs, n) -> new Employee(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class),
                        rs.getString(7), rs.getString(8), rs.getBigDecimal(9), rs.getBigDecimal(10),
                        rs.getBigDecimal(11), rs.getBigDecimal(12), rs.getBigDecimal(13), rs.getBigDecimal(14),
                        rs.getBigDecimal(15), rs.getBigDecimal(16)))
                .list();
    }

    /** Amount per employee and component (live result lines of the run's month partition). */
    public List<Amount> amounts(UUID runId, LocalDate periodMonth) {
        return db.jdbc().sql("""
                        select employment_id, component_code, sum(amount) from pay.result_line
                         where tenant_id = :t and period_month = :pm and run_id = :r
                         group by employment_id, component_code
                         order by employment_id, component_code""")
                .param("t", tenant()).param("pm", periodMonth).param("r", runId)
                .query((rs, n) -> new Amount(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3)))
                .list();
    }

    /** The components with result lines in the runs, ordered by their first line sequence then code. */
    public List<Column> components(List<UUID> runIds, List<LocalDate> months) {
        List<Column> out = new ArrayList<>();
        if (runIds.isEmpty()) {
            return out;
        }
        return db.jdbc().sql("""
                        select l.component_code, max(c.name), max(c.component_type), min(l.line_seq) as seq
                          from pay.result_line l
                          join pay.salary_component c on c.tenant_id = l.tenant_id and c.id = l.component_id
                         where l.tenant_id = :t and l.period_month in (:pms) and l.run_id in (:rs)
                         group by l.component_code
                         order by seq, l.component_code""")
                .param("t", tenant()).param("pms", months).param("rs", runIds)
                .query((rs, n) -> new Column(rs.getString(1), rs.getString(2), rs.getString(3)))
                .list();
    }

    /**
     * The latest approved (APPROVED, PAID or CLOSED) run of the same pay group and run type for an earlier period:
     * the base of the variance report.
     */
    public Optional<PreviousRun> previous(UUID payGroupId, String runType, LocalDate periodMonth, UUID exceptRunId) {
        return db.jdbc().sql("""
                        select id, run_no, period_month, status from pay.payroll_run
                         where tenant_id = :t and pay_group_id = :g and run_type = :type and id <> :r
                           and status in ('APPROVED', 'PAID', 'CLOSED') and period_month < :pm
                         order by period_month desc, approved_at desc nulls last, id desc
                         limit 1""")
                .param("t", tenant()).param("g", payGroupId).param("type", runType).param("r", exceptRunId)
                .param("pm", periodMonth)
                .query((rs, n) -> new PreviousRun(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, LocalDate.class), rs.getString(4)))
                .optional();
    }
}
