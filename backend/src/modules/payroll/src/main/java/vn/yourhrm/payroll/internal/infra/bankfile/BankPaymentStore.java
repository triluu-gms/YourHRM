package vn.yourhrm.payroll.internal.infra.bankfile;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.bank_payment_file} / {@code pay.bank_payment_line} (US-PAY-100). The account number only ever
 * reaches this class sealed ({@code account_no_enc}, the payee's subject key); row audit on the file header.
 */
@Component
public class BankPaymentStore {

    /** A payee of an approved run (net and the identity needed for the file). */
    public record PayeeRow(UUID runEmployeeId, UUID employmentId, UUID personId, String employeeNo, String fullName,
            BigDecimal net, String status) {
    }

    public record FileRow(UUID id, UUID runId, UUID legalEntityId, UUID payerBankAccountId, UUID templateId,
            String templateCode, int templateVersion, int fileSeq, String transferScope, LocalDate paymentDate,
            int lineCount, BigDecimal totalAmount, String status, int generationCount, Instant createdAt,
            UUID createdBy, Instant sentAt, UUID sentBy, Instant cancelledAt, int version, String fileSha256,
            UUID financeApprovedBy, Instant financeApprovedAt) {
    }

    public record NewFile(UUID runId, UUID legalEntityId, UUID payerBankAccountId, UUID templateId,
            String templateCode, int templateVersion, int fileSeq, String transferScope, LocalDate paymentDate,
            int lineCount, BigDecimal totalAmount, int generationCount) {
    }

    /** A line with its account number sealed. */
    public record LineRow(UUID id, UUID fileId, int lineNo, UUID runEmployeeId, UUID employmentId, UUID personId,
            String employeeNo, String payeeName, String bankCode, String branchCode, byte[] accountNoEnc,
            Integer keyVersion, String accountNoLast4, BigDecimal amount, String currencyCode, String transferType,
            String status) {
    }

    private final PayDb db;

    public BankPaymentStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    public List<PayeeRow> payees(UUID runId) {
        return db.jdbc().sql("""
                        select e.id, e.employment_id, e.person_id, p.employee_no, p.full_name, e.net_amount, e.status
                          from pay.run_employee e
                          left join pay.employee_pay_profile p
                                 on p.tenant_id = e.tenant_id and p.employment_id = e.employment_id
                         where e.tenant_id = :t and e.run_id = :r and e.status <> 'EXCLUDED'
                         order by p.employee_no, e.employment_id""")
                .param("t", tenant()).param("r", runId)
                .query((rs, n) -> new PayeeRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getBigDecimal(6),
                        rs.getString(7))).list();
    }

    public List<FileRow> files(UUID runId) {
        return db.jdbc().sql(FILE + " where tenant_id = :t and run_id = :r order by file_seq")
                .param("t", tenant()).param("r", runId).query(BankPaymentStore::file).list();
    }

    public Optional<FileRow> file(UUID id, boolean lock) {
        return db.jdbc().sql(FILE + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(BankPaymentStore::file).optional();
    }

    public int maxFileSeq(UUID runId) {
        Integer v = db.jdbc().sql("""
                        select max(file_seq) from pay.bank_payment_file where tenant_id = :t and run_id = :r""")
                .param("t", tenant()).param("r", runId).query(Integer.class).optional().orElse(null);
        return v == null ? 0 : v;
    }

    public UUID insertFile(NewFile f) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.bank_payment_file (tenant_id, id, run_id, legal_entity_id,
                               payer_bank_account_id, template_id, template_code, template_version, file_seq,
                               transfer_scope, payment_date, line_count, total_amount, status, generation_count,
                               created_by, updated_by)
                        values (:t, :id, :run, :le, :payer, :tpl, :code, :tv, :seq, :scope, :d, :n, :total,
                                'GENERATED', :gen, :by, :by)""")
                .param("t", tenant()).param("id", id).param("run", f.runId()).param("le", f.legalEntityId())
                .param("payer", f.payerBankAccountId()).param("tpl", f.templateId()).param("code", f.templateCode())
                .param("tv", f.templateVersion()).param("seq", f.fileSeq()).param("scope", f.transferScope())
                .param("d", f.paymentDate()).param("n", f.lineCount()).param("total", f.totalAmount())
                .param("gen", f.generationCount()).param("by", actor()).update();
        return id;
    }

    public void insertLine(UUID fileId, int lineNo, UUID runEmployeeId, UUID employmentId, UUID personId,
            String employeeNo, String payeeName, String bankCode, String branchCode, byte[] accountNoEnc,
            int keyVersion, String last4, BigDecimal amount, String currencyCode, String transferType) {
        db.jdbc().sql("""
                        insert into pay.bank_payment_line (tenant_id, id, file_id, line_no, run_employee_id,
                               employment_id, person_id, employee_no, payee_name, bank_code, branch_code,
                               account_no_enc, subject_key_version, account_no_last4, amount, currency_code,
                               transfer_type, created_by, updated_by)
                        values (:t, :id, :f, :no, :re, :emp, :person, :eno, :name, :bank, :branch, :enc, :kv,
                                :last4, :amount, :ccy, :type, :by, :by)""")
                .param("t", tenant()).param("id", Ids.newId()).param("f", fileId).param("no", lineNo)
                .param("re", runEmployeeId).param("emp", employmentId).param("person", personId)
                .param("eno", employeeNo).param("name", payeeName).param("bank", bankCode).param("branch", branchCode)
                .param("enc", accountNoEnc).param("kv", keyVersion).param("last4", last4).param("amount", amount)
                .param("ccy", currencyCode).param("type", transferType).param("by", actor()).update();
    }

    public List<LineRow> lines(UUID fileId) {
        return db.jdbc().sql("""
                        select id, file_id, line_no, run_employee_id, employment_id, person_id, employee_no,
                               payee_name, bank_code, branch_code, account_no_enc, subject_key_version,
                               account_no_last4, amount, currency_code, transfer_type, status
                          from pay.bank_payment_line where tenant_id = :t and file_id = :f order by line_no""")
                .param("t", tenant()).param("f", fileId)
                .query((rs, n) -> new LineRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class),
                        rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getBytes(11),
                        (Integer) rs.getObject(12), rs.getString(13), rs.getBigDecimal(14), rs.getString(15),
                        rs.getString(16), rs.getString(17))).list();
    }

    /** Cancels the live (GENERATED, or FINANCE_APPROVED: BR-PAY-112) files of the run; returns how many. */
    public int cancelGenerated(UUID runId) {
        return db.jdbc().sql("""
                        update pay.bank_payment_file
                           set status = 'CANCELLED', cancelled_at = now(), updated_by = :by, version = version + 1
                         where tenant_id = :t and run_id = :r and status in ('GENERATED','FINANCE_APPROVED')""")
                .param("t", tenant()).param("r", runId).param("by", actor()).update();
    }

    public boolean markSent(UUID id, int version) {
        return db.jdbc().sql("""
                        update pay.bank_payment_file
                           set status = 'SENT', sent_at = now(), sent_by = :by, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status in ('GENERATED','FINANCE_APPROVED')
                           and version = :v""")
                .param("t", tenant()).param("id", id).param("by", actor()).param("v", version).update() == 1;
    }

    /** How many generations the run's files went through (CANCELLED ones included). */
    public int generations(UUID runId) {
        Integer v = db.jdbc().sql("""
                        select max(generation_count) from pay.bank_payment_file where tenant_id = :t and run_id = :r""")
                .param("t", tenant()).param("r", runId).query(Integer.class).optional().orElse(null);
        return v == null ? 0 : v;
    }

    private static final String FILE = """
            select id, run_id, legal_entity_id, payer_bank_account_id, template_id, template_code, template_version,
                   file_seq, transfer_scope, payment_date, line_count, total_amount, status, generation_count,
                   created_at, created_by, sent_at, sent_by, cancelled_at, version, file_sha256,
                   finance_approved_by, finance_approved_at
              from pay.bank_payment_file""";

    private static FileRow file(ResultSet rs, int n) throws SQLException {
        return new FileRow(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("payer_bank_account_id", UUID.class),
                rs.getObject("template_id", UUID.class), rs.getString("template_code"), rs.getInt("template_version"),
                rs.getInt("file_seq"), rs.getString("transfer_scope"), rs.getObject("payment_date", LocalDate.class),
                rs.getInt("line_count"), rs.getBigDecimal("total_amount"), rs.getString("status"),
                rs.getInt("generation_count"), instant(rs, "created_at"), rs.getObject("created_by", UUID.class),
                instant(rs, "sent_at"), rs.getObject("sent_by", UUID.class), instant(rs, "cancelled_at"),
                rs.getInt("version"), rs.getString("file_sha256"), rs.getObject("finance_approved_by", UUID.class),
                instant(rs, "finance_approved_at"));
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
