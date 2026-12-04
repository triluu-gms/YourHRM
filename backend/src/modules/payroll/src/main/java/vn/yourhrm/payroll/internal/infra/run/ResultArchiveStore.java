package vn.yourhrm.payroll.internal.infra.run;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.run.RunStore.LineRow;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.result_archive} (US-PAY-113, ADR-0029 §6, D-03): the result lines of a frozen run compacted into
 * one JSON array per run employee with the SHA-256 of its canonical text, so they can be read back after the monthly
 * {@code result_line} partition is detached and dropped.
 */
@Component
public class ResultArchiveStore {

    private final PayDb db;

    public ResultArchiveStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /** Frozen runs (APPROVED, PAID, CLOSED) of periods before {@code beforeMonth} with lines not yet archived. */
    public List<UUID> runsToArchive(LocalDate beforeMonth) {
        return db.jdbc().sql("""
                        select r.id from pay.payroll_run r
                         where r.tenant_id = :t and r.period_month < :m and r.status in ('APPROVED','PAID','CLOSED')
                           and exists (select 1 from pay.run_employee e
                                        where e.tenant_id = r.tenant_id and e.run_id = r.id
                                          and not exists (select 1 from pay.result_archive a
                                                           where a.tenant_id = e.tenant_id
                                                             and a.run_employee_id = e.id
                                                             and a.period_month = e.period_month))
                         order by r.period_month, r.id""")
                .param("t", tenant()).param("m", beforeMonth).query(UUID.class).list();
    }

    /** Archives the lines of every employee of the run not archived yet; returns the number of employees. */
    public int archive(UUID runId) {
        return db.jdbc().sql("""
                        insert into pay.result_archive (tenant_id, period_month, run_id, run_employee_id, employment_id,
                               line_count, lines, lines_sha256)
                        select e.tenant_id, e.period_month, e.run_id, e.id, e.employment_id, x.n, x.lines,
                               encode(sha256(convert_to(x.lines::text, 'UTF8')), 'hex')
                          from pay.run_employee e
                          cross join lateral (
                                select count(*)::int as n,
                                       coalesce(jsonb_agg(jsonb_build_object(
                                           'component_id', l.component_id, 'component_code', l.component_code,
                                           'component_version_id', l.component_version_id, 'line_seq', l.line_seq,
                                           'segment_key', l.segment_key, 'segment_from', l.segment_from,
                                           'segment_to', l.segment_to, 'qty', l.qty, 'rate', l.rate,
                                           'amount', l.amount, 'amount_unrounded', l.amount_unrounded,
                                           'taxable_amount', l.taxable_amount, 'exempt_amount', l.exempt_amount,
                                           'si_basis_amount', l.si_basis_amount, 'tu_basis_amount', l.tu_basis_amount,
                                           'retro_of_period', l.retro_of_period, 'retro_item_id', l.retro_item_id,
                                           'source_ref', l.source_ref) order by l.line_seq), '[]'::jsonb) as lines
                                  from pay.result_line l
                                 where l.tenant_id = e.tenant_id and l.period_month = e.period_month
                                   and l.run_employee_id = e.id) x
                         where e.tenant_id = :t and e.run_id = :r
                           and not exists (select 1 from pay.result_archive a
                                            where a.tenant_id = e.tenant_id and a.run_employee_id = e.id
                                              and a.period_month = e.period_month)""")
                .param("t", tenant()).param("r", runId).update();
    }

    /** Whether the employee's archive exists and still matches its hash: null = no archive. */
    public Boolean intact(UUID runEmployeeId, LocalDate periodMonth) {
        return db.jdbc().sql("""
                        select encode(sha256(convert_to(lines::text, 'UTF8')), 'hex') = lines_sha256
                          from pay.result_archive
                         where tenant_id = :t and run_employee_id = :re and period_month = :pm""")
                .param("t", tenant()).param("re", runEmployeeId).param("pm", periodMonth).query(Boolean.class)
                .optional().orElse(null);
    }

    /** The archived lines, in the shape of live result lines. */
    public List<LineRow> lines(UUID runEmployeeId, LocalDate periodMonth) {
        return db.jdbc().sql("""
                        select x.component_code, c.name, c.component_type, x.line_seq, x.segment_key, x.segment_from,
                               x.segment_to, x.qty, x.rate, x.amount, x.amount_unrounded, x.taxable_amount,
                               x.exempt_amount, x.source_ref::text
                          from pay.result_archive a
                          cross join lateral jsonb_to_recordset(a.lines) as x(component_id uuid, component_code text,
                                line_seq int, segment_key text, segment_from date, segment_to date, qty numeric,
                                rate numeric, amount numeric, amount_unrounded numeric, taxable_amount numeric,
                                exempt_amount numeric, source_ref jsonb)
                          join pay.salary_component c on c.tenant_id = a.tenant_id and c.id = x.component_id
                         where a.tenant_id = :t and a.run_employee_id = :re and a.period_month = :pm
                         order by x.line_seq""")
                .param("t", tenant()).param("re", runEmployeeId).param("pm", periodMonth)
                .query((rs, n) -> new LineRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getString(5), rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class),
                        rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getBigDecimal(10), rs.getBigDecimal(11),
                        rs.getBigDecimal(12), rs.getBigDecimal(13), rs.getString(14))).list();
    }
}
