package vn.yourhrm.payroll.internal.infra.loan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of loan interest (BR-PAY-091 P2, Dev4 pay-p2): {@code pay.loan_interest_term} (one per loan),
 * {@code pay.loan_interest_schedule} (interest of each instalment; due month = the principal instalment's) and the
 * append-only {@code pay.loan_interest_txn}. Runs in the caller's Payroll transaction.
 */
@Component
public class LoanInterestStore {

    public record Term(UUID id, UUID loanId, String method, BigDecimal annualRatePct, BigDecimal benchmarkRatePct,
            UUID componentId, String componentCode, int version) {
    }

    /** The interest of an instalment joined to its principal instalment (due month, principal status). */
    public record Row(UUID id, UUID loanId, int installmentNo, LocalDate dueMonth, BigDecimal interest,
            BigDecimal paid, BigDecimal benefit, String status, String principalStatus, BigDecimal principalOpen,
            UUID principalRunId, int version) {

        public BigDecimal open() {
            return interest.subtract(paid);
        }
    }

    public record Txn(UUID id, UUID loanId, String type, LocalDate periodMonth, BigDecimal amount, UUID runId,
            String allocationsJson, OffsetDateTime createdAt) {
    }

    private final PayDb db;

    public LoanInterestStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    public Optional<Term> term(UUID loanId) {
        return db.jdbc().sql("""
                        select t.id, t.loan_id, t.interest_method, t.annual_rate_pct, t.benchmark_rate_pct,
                               t.interest_component_id, c.code, t.version
                          from pay.loan_interest_term t
                          join pay.salary_component c on c.tenant_id = t.tenant_id and c.id = t.interest_component_id
                         where t.tenant_id = :t and t.loan_id = :l""")
                .param("t", tenant()).param("l", loanId)
                .query((rs, n) -> new Term(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getObject(6, UUID.class), rs.getString(7),
                        rs.getInt(8)))
                .optional();
    }

    /** Replaces the terms and the interest schedule of a (DRAFT) loan. */
    public void replace(UUID loanId, String method, BigDecimal rate, BigDecimal benchmark, UUID componentId,
            List<Object[]> rows) {
        delete(loanId);
        db.jdbc().sql("""
                        insert into pay.loan_interest_term (tenant_id, loan_id, interest_method, annual_rate_pct,
                               benchmark_rate_pct, interest_component_id, created_by, updated_by)
                        values (:t, :l, :m, :r, :b, :c, :by, :by)""")
                .param("t", tenant()).param("l", loanId).param("m", method).param("r", rate).param("b", benchmark)
                .param("c", componentId).param("by", actor()).update();
        for (Object[] r : rows) {
            db.jdbc().sql("""
                            insert into pay.loan_interest_schedule (tenant_id, loan_id, installment_no,
                                   interest_amount, benefit_amount, created_by, updated_by)
                            values (:t, :l, :no, :amt, :ben, :by, :by)""")
                    .param("t", tenant()).param("l", loanId).param("no", r[0]).param("amt", r[1]).param("ben", r[2])
                    .param("by", actor()).update();
        }
    }

    public void delete(UUID loanId) {
        db.jdbc().sql("delete from pay.loan_interest_schedule where tenant_id = :t and loan_id = :l")
                .param("t", tenant()).param("l", loanId).update();
        db.jdbc().sql("delete from pay.loan_interest_term where tenant_id = :t and loan_id = :l")
                .param("t", tenant()).param("l", loanId).update();
    }

    public List<Row> schedule(UUID loanId) {
        return db.jdbc().sql("""
                        select i.id, i.loan_id, i.installment_no, s.due_month, i.interest_amount, i.paid_amount,
                               i.benefit_amount, i.status, s.status as principal_status,
                               s.principal_amount - s.deducted_amount as principal_open, s.run_id, i.version
                          from pay.loan_interest_schedule i
                          join pay.loan_schedule s on s.tenant_id = i.tenant_id and s.loan_id = i.loan_id
                                                   and s.installment_no = i.installment_no
                         where i.tenant_id = :t and i.loan_id = :l
                         order by i.installment_no""")
                .param("t", tenant()).param("l", loanId)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getObject(4, LocalDate.class), rs.getBigDecimal(5), rs.getBigDecimal(6),
                        rs.getBigDecimal(7), rs.getString(8), rs.getString(9), rs.getBigDecimal(10),
                        rs.getObject(11, UUID.class), rs.getInt(12)))
                .list();
    }

    public void setPaid(UUID rowId, BigDecimal paid, String status, UUID runId) {
        db.jdbc().sql("""
                        update pay.loan_interest_schedule
                           set paid_amount = :p, status = :s, run_id = :r, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("p", paid).param("s", status).param("r", runId).param("by", actor()).param("t", tenant())
                .param("id", rowId).update();
    }

    public void insertTxn(UUID loanId, String type, LocalDate month, BigDecimal amount, UUID runId, String alloc) {
        db.jdbc().sql("""
                        insert into pay.loan_interest_txn (tenant_id, loan_id, txn_type, period_month, amount, run_id,
                               allocations, created_by)
                        values (:t, :l, :type, :m, :amt, :r, cast(:a as jsonb), :by)""")
                .param("t", tenant()).param("l", loanId).param("type", type).param("m", month).param("amt", amount)
                .param("r", runId).param("a", alloc).param("by", actor()).update();
    }

    public List<Txn> ofRun(UUID runId) {
        return txns(" and run_id = :key", runId);
    }

    public List<Txn> ofLoan(UUID loanId) {
        return txns(" and loan_id = :key", loanId);
    }

    private List<Txn> txns(String where, UUID key) {
        return db.jdbc().sql("""
                        select id, loan_id, txn_type, period_month, amount, run_id, allocations::text, created_at
                          from pay.loan_interest_txn where tenant_id = :t""" + where + " order by created_at, id")
                .param("t", tenant()).param("key", key)
                .query((rs, n) -> new Txn(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getObject(4, LocalDate.class), rs.getBigDecimal(5), rs.getObject(6, UUID.class),
                        rs.getString(7), rs.getObject(8, OffsetDateTime.class)))
                .list();
    }
}
