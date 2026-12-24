package vn.yourhrm.payroll.internal.infra.bankfile;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the control of bank payment files (BR-PAY-112, Dev4 pay-p2): file hash and finance approval on
 * {@code pay.bank_payment_file}, the bank result of each {@code pay.bank_payment_line}, the control trail
 * {@code pay.bank_file_control_event} and the imports of the bank's result files ({@code pay.bank_status_import},
 * {@code pay.bank_status_import_row}). Never an account number: last 4 digits only. Caller's Payroll transaction.
 */
@Component
public class BankFileControlStore {

    public record Event(UUID id, UUID fileId, String action, String reason, String fileSha256, String details,
            UUID actorId, Instant occurredAt) {
    }

    /** A line as the status import matches it. */
    public record Line(UUID id, int lineNo, String employeeNo, String payeeName, String bankCode,
            String accountNoLast4, BigDecimal amount, String status, String bankRef, String rejectReason) {
    }

    public record Import(UUID id, String sourceName, String sourceSha256, int rowCount, int paidCount,
            int rejectedCount, int unmatchedCount, BigDecimal paidAmount, BigDecimal rejectedAmount,
            String fileStatusAfter, Instant importedAt, UUID importedBy) {
    }

    public record ImportRow(int rowNo, Integer lineNo, String accountNoLast4, BigDecimal amount, String bankStatus,
            String bankRef, String rejectReason, String matchResult) {
    }

    private final PayDb db;
    private final JsonMapper json;

    public BankFileControlStore(PayDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ============================================================================================ file

    public void setHash(UUID fileId, String sha256) {
        db.jdbc().sql("""
                        update pay.bank_payment_file set file_sha256 = :h, updated_by = :by
                         where tenant_id = :t and id = :id and file_sha256 is null""")
                .param("h", sha256).param("by", actor()).param("t", tenant()).param("id", fileId).update();
    }

    public Optional<String> hash(UUID fileId) {
        return db.jdbc().sql("select file_sha256 from pay.bank_payment_file where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", fileId).query(String.class).optional();
    }

    /** {finance_approved_by, finance_approved_at} of the file. */
    public Optional<Object[]> approval(UUID fileId) {
        return db.jdbc().sql("""
                        select finance_approved_by, finance_approved_at from pay.bank_payment_file
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", fileId)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, OffsetDateTime.class)})
                .optional();
    }

    public boolean approve(UUID fileId, int version) {
        return db.jdbc().sql("""
                        update pay.bank_payment_file
                           set status = 'FINANCE_APPROVED', finance_approved_by = :by, finance_approved_at = now(),
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'GENERATED' and version = :v""")
                .param("by", actor()).param("t", tenant()).param("id", fileId).param("v", version).update() == 1;
    }

    public void setStatus(UUID fileId, String status) {
        db.jdbc().sql("""
                        update pay.bank_payment_file set status = :s, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status <> :s""")
                .param("s", status).param("by", actor()).param("t", tenant()).param("id", fileId).update();
    }

    // ============================================================================================ lines

    public List<Line> lines(UUID fileId) {
        return db.jdbc().sql("""
                        select id, line_no, employee_no, payee_name, bank_code, account_no_last4, amount, status,
                               bank_ref, reject_reason
                          from pay.bank_payment_line where tenant_id = :t and file_id = :f order by line_no""")
                .param("t", tenant()).param("f", fileId)
                .query((rs, n) -> new Line(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getBigDecimal(7), rs.getString(8),
                        rs.getString(9), rs.getString(10)))
                .list();
    }

    public int markLinesSent(UUID fileId) {
        return db.jdbc().sql("""
                        update pay.bank_payment_line set status = 'SENT', updated_by = :by, version = version + 1
                         where tenant_id = :t and file_id = :f and status = 'PENDING'""")
                .param("by", actor()).param("t", tenant()).param("f", fileId).update();
    }

    public void setLineResult(UUID lineId, String status, String bankRef, String rejectReason, UUID importId) {
        db.jdbc().sql("""
                        update pay.bank_payment_line
                           set status = :s, bank_ref = :ref, reject_reason = :reason, status_import_id = :imp,
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("ref", bankRef).param("reason", rejectReason).param("imp", importId)
                .param("by", actor()).param("t", tenant()).param("id", lineId).update();
    }

    // ============================================================================================ trail

    public void event(UUID fileId, UUID runId, String action, String reason, String sha256,
            Map<String, Object> details) {
        db.jdbc().sql("""
                        insert into pay.bank_file_control_event (tenant_id, id, file_id, run_id, action, reason,
                               file_sha256, details, actor_id)
                        values (:t, :id, :f, :r, :a, :reason, :h, cast(:d as jsonb), :by)""")
                .param("t", tenant()).param("id", Ids.newId()).param("f", fileId).param("r", runId)
                .param("a", action).param("reason", reason).param("h", sha256)
                .param("d", json.writeValueAsString(details == null ? Map.of() : details)).param("by", actor())
                .update();
    }

    public List<Event> events(UUID fileId) {
        return db.jdbc().sql("""
                        select id, file_id, action, reason, file_sha256, details::text, actor_id, occurred_at
                          from pay.bank_file_control_event where tenant_id = :t and file_id = :f
                         order by occurred_at, id""")
                .param("t", tenant()).param("f", fileId)
                .query((rs, n) -> new Event(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getObject(7, UUID.class), rs.getObject(8, OffsetDateTime.class).toInstant()))
                .list();
    }

    // ============================================================================================ imports

    public boolean imported(UUID fileId, String sha256) {
        return db.jdbc().sql("""
                        select exists (select 1 from pay.bank_status_import
                                        where tenant_id = :t and file_id = :f and source_sha256 = :h)""")
                .param("t", tenant()).param("f", fileId).param("h", sha256).query(Boolean.class).single();
    }

    public UUID insertImport(UUID id, UUID fileId, String sourceName, String sha256, int rows, int paid,
            int rejected, int unmatched, BigDecimal paidAmount, BigDecimal rejectedAmount, String statusAfter) {
        db.jdbc().sql("""
                        insert into pay.bank_status_import (tenant_id, id, file_id, source_name, source_sha256,
                               row_count, paid_count, rejected_count, unmatched_count, paid_amount, rejected_amount,
                               file_status_after, imported_by)
                        values (:t, :id, :f, :name, :h, :rows, :paid, :rej, :un, :pa, :ra, :st, :by)""")
                .param("t", tenant()).param("id", id).param("f", fileId).param("name", sourceName)
                .param("h", sha256).param("rows", rows).param("paid", paid).param("rej", rejected)
                .param("un", unmatched).param("pa", paidAmount).param("ra", rejectedAmount).param("st", statusAfter)
                .param("by", actor()).update();
        return id;
    }

    public void insertImportRow(UUID importId, ImportRow r, UUID lineId) {
        db.jdbc().sql("""
                        insert into pay.bank_status_import_row (tenant_id, id, import_id, row_no, line_no,
                               account_no_last4, amount, bank_status, bank_ref, reject_reason, match_result, line_id)
                        values (:t, :id, :imp, :row, :line, :last4, :amt, :bs, :ref, :reason, :m, :lid)""")
                .param("t", tenant()).param("id", Ids.newId()).param("imp", importId).param("row", r.rowNo())
                .param("line", r.lineNo()).param("last4", r.accountNoLast4()).param("amt", r.amount())
                .param("bs", r.bankStatus()).param("ref", r.bankRef()).param("reason", r.rejectReason())
                .param("m", r.matchResult()).param("lid", lineId).update();
    }

    public List<Import> imports(UUID fileId) {
        return db.jdbc().sql("""
                        select id, source_name, source_sha256, row_count, paid_count, rejected_count, unmatched_count,
                               paid_amount, rejected_amount, file_status_after, imported_at, imported_by
                          from pay.bank_status_import where tenant_id = :t and file_id = :f order by imported_at, id""")
                .param("t", tenant()).param("f", fileId)
                .query((rs, n) -> new Import(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getInt(7), rs.getBigDecimal(8),
                        rs.getBigDecimal(9), rs.getString(10), rs.getObject(11, OffsetDateTime.class).toInstant(),
                        rs.getObject(12, UUID.class)))
                .list();
    }

    public List<ImportRow> importRows(UUID importId) {
        return db.jdbc().sql("""
                        select row_no, line_no, account_no_last4, amount, bank_status, bank_ref, reject_reason,
                               match_result
                          from pay.bank_status_import_row where tenant_id = :t and import_id = :i order by row_no""")
                .param("t", tenant()).param("i", importId)
                .query((rs, n) -> new ImportRow(rs.getInt(1), (Integer) rs.getObject(2), rs.getString(3),
                        rs.getBigDecimal(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8)))
                .list();
    }
}
