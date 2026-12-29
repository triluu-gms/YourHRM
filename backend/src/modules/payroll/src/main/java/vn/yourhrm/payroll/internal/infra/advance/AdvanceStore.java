package vn.yourhrm.payroll.internal.infra.advance;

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
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the salary advance requests ({@code pay.advance_request}, BR-PAY-090, Dev4 pay-p2). Runs in the caller's
 * Payroll transaction.
 */
@Component
public class AdvanceStore {

    public record Advance(UUID id, String requestNo, UUID employmentId, UUID legalEntityId, LocalDate deductionMonth,
            BigDecimal amount, BigDecimal capAmount, String payChannel, String status, String reason,
            boolean requestedBySelf, UUID loanId, UUID variableInputId, UUID payPeriodId, LocalDate paidAt,
            Instant decidedAt, Instant createdAt, String employeeNo, String fullName, UUID orgUnitId, int version) {
    }

    public record NewAdvance(UUID id, String requestNo, UUID employmentId, UUID legalEntityId,
            LocalDate deductionMonth, BigDecimal amount, BigDecimal capAmount, String payChannel, String reason,
            boolean requestedBySelf, UUID loanId) {
    }

    private final PayDb db;

    public AdvanceStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    private static final String SELECT = """
            select a.id, a.request_no, a.employment_id, a.legal_entity_id, a.deduction_month, a.amount, a.cap_amount,
                   a.pay_channel, a.status, a.reason, a.requested_by_self, a.loan_id, a.variable_input_id,
                   a.pay_period_id, a.paid_at, a.decided_at, a.created_at, p.employee_no, p.full_name, p.org_unit_id,
                   a.version
              from pay.advance_request a
              left join pay.employee_pay_profile p on p.tenant_id = a.tenant_id and p.employment_id = a.employment_id
            """;

    public void insert(NewAdvance n) {
        db.jdbc().sql("""
                        insert into pay.advance_request (tenant_id, id, request_no, employment_id, legal_entity_id,
                               deduction_month, amount, cap_amount, pay_channel, reason, requested_by_self, loan_id,
                               created_by, updated_by)
                        values (:t, :id, :no, :e, :le, :m, :amt, :cap, :ch, :reason, :self, :loan, :by, :by)""")
                .param("t", tenant()).param("id", n.id()).param("no", n.requestNo()).param("e", n.employmentId())
                .param("le", n.legalEntityId()).param("m", n.deductionMonth()).param("amt", n.amount())
                .param("cap", n.capAmount()).param("ch", n.payChannel()).param("reason", n.reason())
                .param("self", n.requestedBySelf()).param("loan", n.loanId()).param("by", actor()).update();
    }

    public Optional<Advance> find(UUID id, boolean forUpdate) {
        return db.jdbc().sql(SELECT + " where a.tenant_id = :t and a.id = :id" + (forUpdate ? " for update of a" : ""))
                .param("t", tenant()).param("id", id).query(this::row).optional();
    }

    public Optional<Advance> byLoan(UUID loanId) {
        return db.jdbc().sql(SELECT + " where a.tenant_id = :t and a.loan_id = :l for update of a")
                .param("t", tenant()).param("l", loanId).query(this::row).optional();
    }

    public List<Advance> list(UUID legalEntityId, UUID employmentId, String status) {
        StringBuilder sql = new StringBuilder(SELECT).append(" where a.tenant_id = :t");
        if (legalEntityId != null) {
            sql.append(" and a.legal_entity_id = :le");
        }
        if (employmentId != null) {
            sql.append(" and a.employment_id = :e");
        }
        if (status != null) {
            sql.append(" and a.status = :s");
        }
        sql.append(" order by a.created_at desc, a.id desc limit 500");
        var q = db.jdbc().sql(sql.toString()).param("t", tenant());
        if (legalEntityId != null) {
            q = q.param("le", legalEntityId);
        }
        if (employmentId != null) {
            q = q.param("e", employmentId);
        }
        if (status != null) {
            q = q.param("s", status);
        }
        return q.query(this::row).list();
    }

    /** The amount of the live (not rejected / cancelled) advances of the employment recovered in {@code month}. */
    public BigDecimal openAmount(UUID employmentId, LocalDate month) {
        return db.jdbc().sql("""
                        select coalesce(sum(amount), 0) from pay.advance_request
                         where tenant_id = :t and employment_id = :e and deduction_month = :m
                           and status in ('PENDING_APPROVAL','APPROVED','PAID','RECOVERED')""")
                .param("t", tenant()).param("e", employmentId).param("m", month).query(BigDecimal.class).single();
    }

    public boolean update(UUID id, int version, String status, UUID variableInputId, UUID payPeriodId,
            LocalDate paidAt, boolean decided) {
        return db.jdbc().sql("""
                        update pay.advance_request
                           set status = :s, variable_input_id = :vi, pay_period_id = :pp, paid_at = :paid,
                               decided_at = case when :decided then now() else decided_at end,
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("s", status).param("vi", variableInputId).param("pp", payPeriodId).param("paid", paidAt)
                .param("decided", decided).param("by", actor()).param("t", tenant()).param("id", id)
                .param("v", version).update() == 1;
    }

    /** Cancels an ACTIVE (not consumed) variable input paying the advance; false when a run already consumed it. */
    public boolean cancelInput(UUID variableInputId) {
        return db.jdbc().sql("""
                        update pay.variable_input set status = 'CANCELLED', updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'ACTIVE'""")
                .param("by", actor()).param("t", tenant()).param("id", variableInputId).update() == 1;
    }

    private Advance row(ResultSet rs, int n) throws SQLException {
        OffsetDateTime decided = rs.getObject("decided_at", OffsetDateTime.class);
        OffsetDateTime created = rs.getObject("created_at", OffsetDateTime.class);
        return new Advance(rs.getObject("id", UUID.class), rs.getString("request_no"),
                rs.getObject("employment_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("deduction_month", LocalDate.class), rs.getBigDecimal("amount"),
                rs.getBigDecimal("cap_amount"), rs.getString("pay_channel"), rs.getString("status"),
                rs.getString("reason"), rs.getBoolean("requested_by_self"), rs.getObject("loan_id", UUID.class),
                rs.getObject("variable_input_id", UUID.class), rs.getObject("pay_period_id", UUID.class),
                rs.getObject("paid_at", LocalDate.class), decided == null ? null : decided.toInstant(),
                created == null ? null : created.toInstant(), rs.getString("employee_no"), rs.getString("full_name"),
                rs.getObject("org_unit_id", UUID.class), rs.getInt("version"));
    }
}
