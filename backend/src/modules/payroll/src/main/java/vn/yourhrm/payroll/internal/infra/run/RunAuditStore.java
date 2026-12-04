package vn.yourhrm.payroll.internal.infra.run;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The audited objects of one payroll run (US-PAY-111): the rows whose row audit or business actions make up the run's
 * history in Core's audit store (object schema {@code pay}, object type = table name, object id = row id).
 */
@Component
public class RunAuditStore {

    public record ObjectRow(String objectType, UUID objectId, String label, String status, Instant createdAt) {
    }

    private final PayDb db;

    public RunAuditStore(PayDb db) {
        this.db = db;
    }

    public List<ObjectRow> objects(UUID runId, UUID payPeriodId) {
        return db.jdbc().sql("""
                        select 'payroll_run' as t, r.id, r.run_no as label, r.status, r.created_at
                          from pay.payroll_run r where r.tenant_id = :t and r.id = :r
                        union all
                        select 'run_attendance_version', v.id, null, null, v.created_at
                          from pay.run_attendance_version v where v.tenant_id = :t and v.payroll_run_id = :r
                        union all
                        select 'run_unlock_request', q.id, null, q.status, q.created_at
                          from pay.run_unlock_request q where q.tenant_id = :t and q.run_id = :r
                        union all
                        select 'run_unlock', u.id, null, null, u.created_at
                          from pay.run_unlock u where u.tenant_id = :t and u.run_id = :r
                        union all
                        select 'input_batch', b.id, null, b.status, b.created_at
                          from pay.input_batch b where b.tenant_id = :t and b.pay_period_id = :p
                        union all
                        select 'bank_payment_file', f.id, f.template_code || ' #' || f.file_seq, f.status,
                               f.created_at
                          from pay.bank_payment_file f where f.tenant_id = :t and f.run_id = :r
                        union all
                        select 'gl_journal', j.id, j.journal_no, j.status, j.created_at
                          from pay.gl_journal j where j.tenant_id = :t and j.run_id = :r
                        order by 5, 1, 2""")
                .param("t", TenantContext.current().tenantId()).param("r", runId).param("p", payPeriodId)
                .query((rs, n) -> {
                    OffsetDateTime at = rs.getObject(5, OffsetDateTime.class);
                    return new ObjectRow(rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3),
                            rs.getString(4), at == null ? null : at.toInstant());
                }).list();
    }
}
