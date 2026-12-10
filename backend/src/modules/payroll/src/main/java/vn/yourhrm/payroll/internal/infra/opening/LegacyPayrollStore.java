package vn.yourhrm.payroll.internal.infra.opening;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.onboarding.PayrollComparisonSource.Amount;
import vn.yourhrm.shared.common.onboarding.PayrollComparisonSource.ComparisonRun;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of Payroll's part of the SaaS go-live programme: the legacy final payroll lines ({@code pay.legacy_payroll_line},
 * BR-SAAS-073), the results of a COMPARISON run, and the ADJUSTMENT rows of {@code pay.ytd_balance} written from an
 * approved opening-balance adjustment batch (BR-SAAS-088). Runs inside the caller's Payroll transaction.
 */
@Component
public class LegacyPayrollStore {

    private final PayDb db;

    public LegacyPayrollStore(PayDb db) {
        this.db = db;
    }

    /** Upsert by (legal entity, month, employee, legacy code); true when the line was created. */
    public boolean upsertLegacy(UUID legalEntityId, LocalDate month, UUID employmentId, String employeeNo,
            String legacyCode, String legacyName, String elementCode, BigDecimal amount, UUID jobId) {
        return Boolean.TRUE.equals(db.jdbc().sql("""
                        insert into pay.legacy_payroll_line (tenant_id, id, legal_entity_id, period_month, employment_id,
                               employee_no, legacy_code, legacy_name, element_code, amount, import_job_id, created_by,
                               updated_by)
                        values (:t, :id, :le, :m, :emp, :no, :code, :name, :el, :amt, :job, :by, :by)
                        on conflict (tenant_id, legal_entity_id, period_month, employee_no, legacy_code) do update
                           set legacy_name = excluded.legacy_name, element_code = excluded.element_code,
                               amount = excluded.amount, import_job_id = excluded.import_job_id,
                               employment_id = excluded.employment_id, updated_by = excluded.updated_by
                        returning (xmax = 0)""")
                .param("t", tenant()).param("id", Ids.newId()).param("le", legalEntityId).param("m", month)
                .param("emp", employmentId).param("no", employeeNo).param("code", legacyCode).param("name", legacyName)
                .param("el", elementCode).param("amt", amount).param("job", jobId)
                .param("by", TenantContext.current().userAccountId())
                .query(Boolean.class).single());
    }

    public UUID legacyId(UUID legalEntityId, LocalDate month, String employeeNo, String legacyCode) {
        return db.jdbc().sql("""
                        select id from pay.legacy_payroll_line where tenant_id = :t and legal_entity_id = :le
                           and period_month = :m and employee_no = :no and legacy_code = :code""")
                .param("t", tenant()).param("le", legalEntityId).param("m", month).param("no", employeeNo)
                .param("code", legacyCode).query(UUID.class).single();
    }

    public int deleteLegacy(List<UUID> ids) {
        return ids.isEmpty() ? 0 : db.jdbc().sql("delete from pay.legacy_payroll_line where tenant_id = :t"
                        + " and id = any(cast(:ids as uuid[]))")
                .param("t", tenant()).param("ids", ids.toArray(UUID[]::new)).update();
    }

    public List<Amount> legacy(UUID legalEntityId, LocalDate month) {
        return db.jdbc().sql("""
                        select l.employee_no, p.full_name, l.element_code, l.legacy_code, l.amount
                          from pay.legacy_payroll_line l
                          left join pay.employee_pay_profile p on p.tenant_id = l.tenant_id
                               and p.employment_id = l.employment_id
                         where l.tenant_id = :t and l.legal_entity_id = :le and l.period_month = :m
                         order by l.employee_no, l.legacy_code""")
                .param("t", tenant()).param("le", legalEntityId).param("m", month)
                .query((rs, n) -> new Amount(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBigDecimal(5)))
                .list();
    }

    public Optional<ComparisonRun> run(UUID runId) {
        return db.jdbc().sql("""
                        select id, run_no, legal_entity_id, period_month, run_type, status
                          from pay.payroll_run where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", runId)
                .query((rs, n) -> new ComparisonRun(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class), rs.getString(5),
                        rs.getString(6)))
                .optional();
    }

    /** The run's component lines and its gross-to-net totals per employee. */
    public List<Amount> results(UUID runId) {
        List<Amount> lines = db.jdbc().sql("""
                        select p.employee_no, p.full_name, rl.component_code, sum(rl.amount)
                          from pay.result_line rl
                          join pay.payroll_run r on r.tenant_id = rl.tenant_id and r.id = rl.run_id
                               and r.period_month = rl.period_month
                          join pay.employee_pay_profile p on p.tenant_id = rl.tenant_id
                               and p.employment_id = rl.employment_id
                         where rl.tenant_id = :t and rl.run_id = :r
                         group by p.employee_no, p.full_name, rl.component_code""")
                .param("t", tenant()).param("r", runId)
                .query((rs, n) -> new Amount(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(3),
                        rs.getBigDecimal(4)))
                .list();
        List<Amount> totals = db.jdbc().sql("""
                        select p.employee_no, p.full_name, t.code, t.amount
                          from pay.run_employee e
                          join pay.employee_pay_profile p on p.tenant_id = e.tenant_id
                               and p.employment_id = e.employment_id
                          cross join lateral (values ('TOTAL.GROSS', e.gross_amount),
                                                     ('TOTAL.TAXABLE_INCOME', e.taxable_income_amount),
                                                     ('TOTAL.EMPLOYEE_INSURANCE', e.si_ee_amount),
                                                     ('TOTAL.EMPLOYER_INSURANCE', e.si_er_amount),
                                                     ('TOTAL.PIT', e.pit_amount),
                                                     ('TOTAL.DEDUCTIONS', e.deduction_amount),
                                                     ('TOTAL.NET', e.net_amount)) t(code, amount)
                         where e.tenant_id = :t and e.run_id = :r and e.status <> 'EXCLUDED'""")
                .param("t", tenant()).param("r", runId)
                .query((rs, n) -> new Amount(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(3),
                        rs.getBigDecimal(4)))
                .list();
        return java.util.stream.Stream.concat(lines.stream(), totals.stream()).toList();
    }

    /**
     * Adds {@code delta} to the ADJUSTMENT row of (employment, month, code). {@code pay.ytd_balance} is write-once (no
     * UPDATE grant) and keeps one ADJUSTMENT row per key, so the row is replaced by one holding the new sum.
     */
    public void addYtdAdjustment(UUID employmentId, UUID legalEntityId, LocalDate month, String code,
            BigDecimal delta) {
        BigDecimal before = db.jdbc().sql("""
                        delete from pay.ytd_balance where tenant_id = :t and employment_id = :emp and balance_month = :m
                           and balance_code = :c and source = 'ADJUSTMENT' and run_id is null
                        returning amount""")
                .param("t", tenant()).param("emp", employmentId).param("m", month).param("c", code)
                .query(BigDecimal.class).optional().orElse(BigDecimal.ZERO);
        db.jdbc().sql("""
                        insert into pay.ytd_balance (tenant_id, id, employment_id, legal_entity_id, tax_year,
                               balance_month, balance_code, amount, source, created_by)
                        values (:t, :id, :emp, :le, :y, :m, :c, :d, 'ADJUSTMENT', :by)""")
                .param("t", tenant()).param("id", Ids.newId()).param("emp", employmentId).param("le", legalEntityId)
                .param("y", month.getYear()).param("m", month).param("c", code).param("d", before.add(delta))
                .param("by", TenantContext.current().userAccountId()).update();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
