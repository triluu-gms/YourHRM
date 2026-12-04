package vn.yourhrm.payroll.internal.infra.payslip;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.payslip_print_batch} (US-PAY-097, append-only: one row per printed PDF of a run and pay group) and
 * the PRINT deliveries of its payslips. Runs inside the caller's Payroll transaction.
 */
@Component
public class PayslipPrintStore {

    public record Batch(UUID id, UUID runId, UUID legalEntityId, UUID payGroupId, int batchNo, int payslipCount,
            UUID documentId, String documentSha256, Instant createdAt, UUID createdBy) {
    }

    private final PayDb db;

    public PayslipPrintStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /** Records a batch (its number is the next of the run); returns it. */
    public Batch insert(UUID id, UUID runId, UUID legalEntityId, UUID payGroupId, int count, UUID documentId,
            String sha256) {
        db.jdbc().sql("""
                        insert into pay.payslip_print_batch (tenant_id, id, run_id, legal_entity_id, pay_group_id,
                               batch_no, payslip_count, document_id, document_sha256, created_by)
                        select :t, :id, :run, :le, :g, coalesce(max(batch_no), 0) + 1, :n, :doc, :sha, :by
                          from pay.payslip_print_batch where tenant_id = :t and run_id = :run""")
                .param("t", tenant()).param("id", id).param("run", runId).param("le", legalEntityId)
                .param("g", payGroupId).param("n", count).param("doc", documentId).param("sha", sha256)
                .param("by", TenantContext.current().userAccountId()).update();
        return find(id).orElseThrow();
    }

    public Optional<Batch> find(UUID id) {
        return db.jdbc().sql("select * from pay.payslip_print_batch where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(PayslipPrintStore::map).optional();
    }

    public List<Batch> ofRun(UUID runId) {
        return db.jdbc().sql("""
                        select * from pay.payslip_print_batch where tenant_id = :t and run_id = :run order by batch_no""")
                .param("t", tenant()).param("run", runId).query(PayslipPrintStore::map).list();
    }

    /** A PRINT delivery of a payslip in a batch. */
    public void printed(UUID payslipId, UUID batchId) {
        db.jdbc().sql("""
                        insert into pay.payslip_delivery (tenant_id, payslip_id, channel, attempt_no, status, sent_at,
                               print_batch_id, created_by, updated_by)
                        select :t, :p, 'PRINT', coalesce(max(attempt_no), 0) + 1, 'PRINTED', now(), :b, :by, :by
                          from pay.payslip_delivery where tenant_id = :t and payslip_id = :p and channel = 'PRINT'""")
                .param("t", tenant()).param("p", payslipId).param("b", batchId)
                .param("by", TenantContext.current().userAccountId()).update();
    }

    private static Batch map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        OffsetDateTime created = rs.getObject("created_at", OffsetDateTime.class);
        return new Batch(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("pay_group_id", UUID.class),
                rs.getInt("batch_no"), rs.getInt("payslip_count"), rs.getObject("document_id", UUID.class),
                rs.getString("document_sha256"), created == null ? null : created.toInstant(),
                rs.getObject("created_by", UUID.class));
    }
}
