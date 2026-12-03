package vn.yourhrm.payroll.internal.infra.loan;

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
 * SQL of employee loans and advances (US-PAY-089/090/105): {@code pay.loan}, its instalment schedule
 * {@code pay.loan_schedule} and its ledger {@code pay.loan_transaction}. Runs inside the caller's Payroll transaction.
 */
@Component
public class LoanStore {

    /**
     * A loan with the instalment component's code and the employee (from the pay profile).
     *
     * @param componentCode the DEDUCTION component of the instalment line, null = kernel default
     */
    public record Loan(UUID id, UUID employmentId, UUID legalEntityId, String loanNo, String loanType,
            BigDecimal principal, BigDecimal outstanding, Integer installmentCount, BigDecimal installmentAmount,
            LocalDate startMonth, String status, UUID componentId, String componentCode, LocalDate pausedFrom,
            String pauseReason, String note, String source, UUID importJobId, UUID workflowInstanceId,
            LocalDate disbursedAt, LocalDate settledAt, String employeeNo, String fullName, UUID orgUnitId,
            int version) {
    }

    public record NewLoan(UUID id, UUID employmentId, UUID legalEntityId, String loanNo, String loanType,
            BigDecimal principal, BigDecimal outstanding, Integer installmentCount, BigDecimal installmentAmount,
            LocalDate startMonth, String status, UUID componentId, String note, String source, UUID importJobId,
            LocalDate disbursedAt) {
    }

    /** @param status SCHEDULED, DEDUCTED, PARTIAL, SKIPPED, CARRIED or WAIVED */
    public record Instalment(UUID id, UUID loanId, int installmentNo, LocalDate dueMonth, BigDecimal principal,
            BigDecimal deducted, String status, UUID runId, int version) {

        public BigDecimal open() {
            return principal.subtract(deducted);
        }
    }

    /** One ledger movement; {@code allocationsJson} = [{"installmentNo": n, "amount": x}]. */
    public record Txn(UUID id, UUID loanId, String type, LocalDate date, LocalDate periodMonth, BigDecimal amount,
            BigDecimal outstandingAfter, UUID runId, String allocationsJson, String note, Instant createdAt) {
    }

    private final PayDb db;

    public LoanStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ================================================================================================== loans

    private static final String SELECT = """
            select l.id, l.employment_id, l.legal_entity_id, l.loan_no, l.loan_type, l.principal_amount,
                   l.outstanding_amount, l.installment_count, l.installment_amount, l.start_month, l.status,
                   l.component_id, c.code as component_code, l.paused_from, l.pause_reason, l.note, l.source,
                   l.import_job_id, l.workflow_instance_id, l.disbursed_at, l.settled_at, p.employee_no, p.full_name,
                   p.org_unit_id, l.version
              from pay.loan l
              left join pay.salary_component c on c.tenant_id = l.tenant_id and c.id = l.component_id
              left join pay.employee_pay_profile p on p.tenant_id = l.tenant_id and p.employment_id = l.employment_id
            """;

    public void insert(NewLoan l) {
        db.jdbc().sql("""
                        insert into pay.loan (tenant_id, id, employment_id, legal_entity_id, loan_no, loan_type,
                               principal_amount, outstanding_amount, installment_count, installment_amount, start_month,
                               status, component_id, note, source, import_job_id, disbursed_at, created_by, updated_by)
                        values (:t, :id, :emp, :le, :no, :type, :principal, :outstanding, :count, :amount, :start,
                                :status, :component, :note, :source, :job, :disbursed, :by, :by)""")
                .param("t", tenant()).param("id", l.id()).param("emp", l.employmentId())
                .param("le", l.legalEntityId()).param("no", l.loanNo()).param("type", l.loanType())
                .param("principal", l.principal()).param("outstanding", l.outstanding())
                .param("count", l.installmentCount() == null ? null : l.installmentCount().shortValue())
                .param("amount", l.installmentAmount()).param("start", l.startMonth()).param("status", l.status())
                .param("component", l.componentId()).param("note", l.note()).param("source", l.source())
                .param("job", l.importJobId()).param("disbursed", l.disbursedAt()).param("by", actor()).update();
    }

    public Optional<Loan> find(UUID id, boolean forUpdate) {
        return db.jdbc().sql(SELECT + " where l.tenant_id = :t and l.id = :id" + (forUpdate ? " for update of l" : ""))
                .param("t", tenant()).param("id", id).query(LoanStore::loan).optional();
    }

    public boolean loanNoTaken(String loanNo) {
        return db.jdbc().sql("select exists (select 1 from pay.loan where tenant_id = :t and loan_no = :no)")
                .param("t", tenant()).param("no", loanNo).query(Boolean.class).single();
    }

    /** Loans of an employment or of a legal entity, newest first. */
    public List<Loan> list(UUID employmentId, UUID legalEntityId, String status) {
        return db.jdbc().sql(SELECT + """
                         where l.tenant_id = :t
                           and (cast(:emp as uuid) is null or l.employment_id = :emp)
                           and (cast(:le as uuid) is null or l.legal_entity_id = :le)
                           and (cast(:st as text) is null or l.status = :st)
                         order by l.start_month desc, l.loan_no""")
                .param("t", tenant()).param("emp", employmentId).param("le", legalEntityId).param("st", status)
                .query(LoanStore::loan).list();
    }

    /** Loans the payroll recovers from (ACTIVE, or PAUSED: settled on exit) that still have a balance. */
    public List<Loan> recoverable(UUID employmentId, LocalDate month) {
        return db.jdbc().sql(SELECT + """
                         where l.tenant_id = :t and l.employment_id = :emp and l.status in ('ACTIVE', 'PAUSED')
                           and l.outstanding_amount > 0 and l.start_month <= :m
                         order by l.start_month, l.loan_no""")
                .param("t", tenant()).param("emp", employmentId).param("m", month).query(LoanStore::loan).list();
    }

    public List<Loan> ofImportJob(UUID jobId) {
        return db.jdbc().sql(SELECT + " where l.tenant_id = :t and l.import_job_id = :j order by l.loan_no")
                .param("t", tenant()).param("j", jobId).query(LoanStore::loan).list();
    }

    /** Changes status, balance and pause fields under optimistic locking (version + 1). */
    public boolean update(UUID id, int version, String status, BigDecimal outstanding, LocalDate pausedFrom,
            String pauseReason, UUID workflowInstanceId, LocalDate disbursedAt, LocalDate settledAt) {
        return db.jdbc().sql("""
                        update pay.loan set status = :status, outstanding_amount = :outstanding,
                               paused_from = :paused, pause_reason = :reason, workflow_instance_id = :wf,
                               disbursed_at = :disbursed, settled_at = :settled, version = version + 1, updated_by = :by
                         where tenant_id = :t and id = :id and version = :v""")
                .param("status", status).param("outstanding", outstanding).param("paused", pausedFrom)
                .param("reason", pauseReason).param("wf", workflowInstanceId).param("disbursed", disbursedAt)
                .param("settled", settledAt).param("by", actor()).param("t", tenant()).param("id", id)
                .param("v", version).update() == 1;
    }

    /** OB_LOAN rollback: the loans of the job with their schedule and ledger. */
    public int deleteOpening(UUID jobId) {
        db.jdbc().sql("""
                        delete from pay.loan_schedule s using pay.loan l
                         where s.tenant_id = :t and l.tenant_id = s.tenant_id and l.id = s.loan_id
                           and l.import_job_id = :j and l.source = 'OPENING'""")
                .param("t", tenant()).param("j", jobId).update();
        return db.jdbc().sql("delete from pay.loan where tenant_id = :t and import_job_id = :j and source = 'OPENING'")
                .param("t", tenant()).param("j", jobId).update();
    }

    // ================================================================================================ schedule

    public void insertInstalment(UUID loanId, int no, LocalDate dueMonth, BigDecimal principal) {
        db.jdbc().sql("""
                        insert into pay.loan_schedule (tenant_id, id, loan_id, installment_no, due_month,
                               principal_amount, created_by, updated_by)
                        values (:t, :id, :loan, :no, :due, :p, :by, :by)""")
                .param("t", tenant()).param("id", Ids.newId()).param("loan", loanId).param("no", (short) no)
                .param("due", dueMonth).param("p", principal).param("by", actor()).update();
    }

    public List<Instalment> schedule(UUID loanId) {
        return db.jdbc().sql("""
                        select id, loan_id, installment_no, due_month, principal_amount, deducted_amount, status, run_id,
                               version
                          from pay.loan_schedule where tenant_id = :t and loan_id = :loan order by installment_no""")
                .param("t", tenant()).param("loan", loanId)
                .query((rs, n) -> new Instalment(rs.getObject("id", UUID.class), rs.getObject("loan_id", UUID.class),
                        rs.getInt("installment_no"), rs.getObject("due_month", LocalDate.class),
                        rs.getBigDecimal("principal_amount"), rs.getBigDecimal("deducted_amount"),
                        rs.getString("status"), rs.getObject("run_id", UUID.class), rs.getInt("version")))
                .list();
    }

    public void updateInstalment(UUID id, LocalDate dueMonth, BigDecimal deducted, String status, UUID runId) {
        db.jdbc().sql("""
                        update pay.loan_schedule set due_month = :due, deducted_amount = :d, status = :s, run_id = :run,
                               version = version + 1, updated_by = :by
                         where tenant_id = :t and id = :id""")
                .param("due", dueMonth).param("d", deducted).param("s", status).param("run", runId)
                .param("by", actor()).param("t", tenant()).param("id", id).update();
    }

    // ================================================================================================== ledger

    public void insertTxn(UUID loanId, String type, LocalDate date, LocalDate periodMonth, BigDecimal amount,
            BigDecimal outstandingAfter, UUID runId, UUID importJobId, String allocationsJson, String note) {
        db.jdbc().sql("""
                        insert into pay.loan_transaction (tenant_id, id, loan_id, txn_type, txn_date, period_month,
                               amount, outstanding_after, run_id, import_job_id, allocations, note, created_by)
                        values (:t, :id, :loan, :type, :d, :m, :amount, :after, :run, :job, cast(:alloc as jsonb),
                                :note, :by)""")
                .param("t", tenant()).param("id", Ids.newId()).param("loan", loanId).param("type", type)
                .param("d", date).param("m", periodMonth).param("amount", amount).param("after", outstandingAfter)
                .param("run", runId).param("job", importJobId).param("alloc", allocationsJson == null ? "[]"
                        : allocationsJson)
                .param("note", note).param("by", actor()).update();
    }

    private static final String TXN = """
            select id, loan_id, txn_type, txn_date, period_month, amount, outstanding_after, run_id,
                   allocations::text as allocations, note, created_at
              from pay.loan_transaction""";

    public List<Txn> transactions(UUID loanId) {
        return db.jdbc().sql(TXN + " where tenant_id = :t and loan_id = :loan order by created_at, id")
                .param("t", tenant()).param("loan", loanId).query(LoanStore::txn).list();
    }

    /** The PAYROLL and REVERSAL movements of a run, oldest first. */
    public List<Txn> ofRun(UUID runId) {
        return db.jdbc().sql(TXN + " where tenant_id = :t and run_id = :run order by created_at, id")
                .param("t", tenant()).param("run", runId).query(LoanStore::txn).list();
    }

    // ================================================================================================= mapping

    private static Loan loan(ResultSet rs, int n) throws SQLException {
        Object count = rs.getObject("installment_count");
        return new Loan(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getString("loan_no"), rs.getString("loan_type"),
                rs.getBigDecimal("principal_amount"), rs.getBigDecimal("outstanding_amount"),
                count == null ? null : ((Number) count).intValue(), rs.getBigDecimal("installment_amount"),
                rs.getObject("start_month", LocalDate.class), rs.getString("status"),
                rs.getObject("component_id", UUID.class), rs.getString("component_code"),
                rs.getObject("paused_from", LocalDate.class), rs.getString("pause_reason"), rs.getString("note"),
                rs.getString("source"), rs.getObject("import_job_id", UUID.class),
                rs.getObject("workflow_instance_id", UUID.class), rs.getObject("disbursed_at", LocalDate.class),
                rs.getObject("settled_at", LocalDate.class), rs.getString("employee_no"), rs.getString("full_name"),
                rs.getObject("org_unit_id", UUID.class), rs.getInt("version"));
    }

    private static Txn txn(ResultSet rs, int n) throws SQLException {
        return new Txn(rs.getObject("id", UUID.class), rs.getObject("loan_id", UUID.class),
                rs.getString("txn_type"), rs.getObject("txn_date", LocalDate.class),
                rs.getObject("period_month", LocalDate.class), rs.getBigDecimal("amount"),
                rs.getBigDecimal("outstanding_after"), rs.getObject("run_id", UUID.class),
                rs.getString("allocations"), rs.getString("note"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
