package vn.yourhrm.payroll.internal.infra.payment;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the payment methods of employments ({@code pay.payment_method}, Pattern A) and of the cash pay lists of
 * runs ({@code pay.split_payment_cash}) (BR-PAY-111, Dev4 pay-p2). Runs in the caller's Payroll transaction.
 */
@Component
public class PaymentStore {

    public record Method(UUID id, UUID employmentId, UUID legalEntityId, String method, String cashType,
            BigDecimal cashValue, LocalDate validFrom, LocalDate validTo, String reason, String status,
            String employeeNo, String fullName, int version) {
    }

    public record CashRow(UUID id, UUID runId, int generation, UUID runEmployeeId, UUID employmentId, UUID personId,
            String employeeNo, String payeeName, BigDecimal amount, String currencyCode, String status, Instant paidAt,
            UUID paidBy, String receiptNo, int version) {
    }

    private final PayDb db;

    public PaymentStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ============================================================================================ methods

    private static final String METHOD = """
            select m.id, m.employment_id, m.legal_entity_id, m.method, m.cash_type, m.cash_value, m.valid_from,
                   m.valid_to, m.reason, m.status, p.employee_no, p.full_name, m.version
              from pay.payment_method m
              left join pay.employee_pay_profile p on p.tenant_id = m.tenant_id and p.employment_id = m.employment_id
            """;

    public UUID insertMethod(UUID employmentId, UUID legalEntityId, String method, String cashType,
            BigDecimal cashValue, LocalDate validFrom, LocalDate validTo, String reason) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into pay.payment_method (tenant_id, id, employment_id, legal_entity_id, method,
                                   cash_type, cash_value, valid_from, valid_to, reason, created_by, updated_by)
                            values (:t, :id, :e, :le, :m, :ct, :cv, :from, :to, :reason, :by, :by)""")
                    .param("t", tenant()).param("id", id).param("e", employmentId).param("le", legalEntityId)
                    .param("m", method).param("ct", cashType).param("cv", cashValue).param("from", validFrom)
                    .param("to", validTo).param("reason", reason).param("by", actor()).update();
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMessage()).contains("payment_method_period_ex")) {
                throw ApiException.conflict("payment-method-overlap", "Another payment method of the employee"
                        + " covers these dates; end it first");
            }
            throw e;
        }
        return id;
    }

    /** Ends the method on {@code validTo} (exclusive) or cancels it. */
    public boolean endMethod(UUID id, int version, LocalDate validTo, String status) {
        return db.jdbc().sql("""
                        update pay.payment_method set valid_to = :to, status = :s, updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and id = :id and version = :v and status = 'ACTIVE'""")
                .param("to", validTo).param("s", status).param("by", actor()).param("t", tenant()).param("id", id)
                .param("v", version).update() == 1;
    }

    public Optional<Method> method(UUID id) {
        return db.jdbc().sql(METHOD + " where m.tenant_id = :t and m.id = :id").param("t", tenant()).param("id", id)
                .query(PaymentStore::method).optional();
    }

    public List<Method> methods(UUID legalEntityId, UUID employmentId) {
        StringBuilder sql = new StringBuilder(METHOD).append(" where m.tenant_id = :t");
        if (legalEntityId != null) {
            sql.append(" and m.legal_entity_id = :le");
        }
        if (employmentId != null) {
            sql.append(" and m.employment_id = :e");
        }
        sql.append(" order by p.employee_no, m.valid_from desc");
        var q = db.jdbc().sql(sql.toString()).param("t", tenant());
        if (legalEntityId != null) {
            q = q.param("le", legalEntityId);
        }
        if (employmentId != null) {
            q = q.param("e", employmentId);
        }
        return q.query(PaymentStore::method).list();
    }

    /** The ACTIVE method of each employment on {@code date} (none = transfer only). */
    public Map<UUID, Method> methodsOn(Collection<UUID> employmentIds, LocalDate date) {
        Map<UUID, Method> out = new HashMap<>();
        if (employmentIds.isEmpty()) {
            return out;
        }
        db.jdbc().sql(METHOD + """
                         where m.tenant_id = :t and m.status = 'ACTIVE' and m.valid_during @> cast(:d as date)
                           and m.employment_id in (:emps)""")
                .param("t", tenant()).param("d", date).param("emps", employmentIds)
                .query(PaymentStore::method).list().forEach(m -> out.put(m.employmentId(), m));
        return out;
    }

    private static Method method(ResultSet rs, int n) throws SQLException {
        return new Method(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getString("method"), rs.getString("cash_type"),
                rs.getBigDecimal("cash_value"), rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class), rs.getString("reason"), rs.getString("status"),
                rs.getString("employee_no"), rs.getString("full_name"), rs.getInt("version"));
    }

    // ============================================================================================ cash list

    private static final String CASH = """
            select id, run_id, generation, run_employee_id, employment_id, person_id, employee_no, payee_name, amount,
                   currency_code, status, paid_at, paid_by, receipt_no, version
              from pay.split_payment_cash""";

    public void insertCash(UUID runId, int generation, UUID runEmployeeId, UUID employmentId, UUID personId,
            String employeeNo, String payeeName, BigDecimal amount, String currencyCode) {
        db.jdbc().sql("""
                        insert into pay.split_payment_cash (tenant_id, id, run_id, generation, run_employee_id,
                               employment_id, person_id, employee_no, payee_name, amount, currency_code, created_by,
                               updated_by)
                        values (:t, :id, :r, :g, :re, :e, :p, :no, :name, :amt, :ccy, :by, :by)""")
                .param("t", tenant()).param("id", Ids.newId()).param("r", runId).param("g", (short) generation)
                .param("re", runEmployeeId).param("e", employmentId).param("p", personId).param("no", employeeNo)
                .param("name", payeeName).param("amt", amount).param("ccy", currencyCode).param("by", actor())
                .update();
    }

    /** Cancels the PENDING cash rows of the run (a regeneration); returns how many. */
    public int cancelPendingCash(UUID runId) {
        return db.jdbc().sql("""
                        update pay.split_payment_cash set status = 'CANCELLED', updated_by = :by, version = version + 1
                         where tenant_id = :t and run_id = :r and status = 'PENDING'""")
                .param("by", actor()).param("t", tenant()).param("r", runId).update();
    }

    public boolean anyCashPaid(UUID runId) {
        return db.jdbc().sql("""
                        select exists (select 1 from pay.split_payment_cash
                                        where tenant_id = :t and run_id = :r and status = 'PAID')""")
                .param("t", tenant()).param("r", runId).query(Boolean.class).single();
    }

    public List<CashRow> cash(UUID runId, boolean liveOnly) {
        return db.jdbc().sql(CASH + " where tenant_id = :t and run_id = :r"
                        + (liveOnly ? " and status <> 'CANCELLED'" : "") + " order by generation, employee_no, id")
                .param("t", tenant()).param("r", runId).query(PaymentStore::cash).list();
    }

    public Optional<CashRow> cashRow(UUID id, boolean lock) {
        return db.jdbc().sql(CASH + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(PaymentStore::cash).optional();
    }

    public boolean markCashPaid(UUID id, int version, String receiptNo) {
        return db.jdbc().sql("""
                        update pay.split_payment_cash
                           set status = 'PAID', paid_at = now(), paid_by = :by, receipt_no = :rec, updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and id = :id and version = :v and status = 'PENDING'""")
                .param("by", actor()).param("rec", receiptNo).param("t", tenant()).param("id", id)
                .param("v", version).update() == 1;
    }

    private static CashRow cash(ResultSet rs, int n) throws SQLException {
        OffsetDateTime paid = rs.getObject("paid_at", OffsetDateTime.class);
        return new CashRow(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
                rs.getInt("generation"), rs.getObject("run_employee_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getString("employee_no"), rs.getString("payee_name"), rs.getBigDecimal("amount"),
                rs.getString("currency_code"), rs.getString("status"), paid == null ? null : paid.toInstant(),
                rs.getObject("paid_by", UUID.class), rs.getString("receipt_no"), rs.getInt("version"));
    }
}
