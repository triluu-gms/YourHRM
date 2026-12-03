package vn.yourhrm.payroll.internal.infra.loan;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of deduction orders (US-PAY-091/092; BR-PAY-092/093): {@code pay.deduction_order} and what each approved run
 * recovered of them, {@code pay.deduction_recovery}. Runs inside the caller's Payroll transaction.
 */
@Component
public class DeductionStore {

    public record Order(UUID id, UUID employmentId, UUID legalEntityId, String orderType, UUID componentId,
            String componentCode, String componentName, String amountType, BigDecimal amount, BigDecimal pct,
            BigDecimal capPct, BigDecimal totalAmount, BigDecimal recoveredAmount, BigDecimal carriedAmount,
            int priority, LocalDate fromMonth, LocalDate toMonth, String sourceType, UUID sourceRefId,
            String referenceNo, String note, String status, String employeeNo, String fullName, int version) {
    }

    public record NewOrder(UUID id, UUID employmentId, UUID legalEntityId, String orderType, UUID componentId,
            String amountType, BigDecimal amount, BigDecimal pct, BigDecimal capPct, BigDecimal totalAmount,
            int priority, LocalDate fromMonth, LocalDate toMonth, String sourceType, UUID sourceRefId,
            String referenceNo, String note) {
    }

    public record Recovery(UUID id, UUID orderId, UUID runId, UUID employmentId, LocalDate periodMonth,
            BigDecimal due, BigDecimal recovered, BigDecimal carried, BigDecimal carriedBefore, String statusBefore,
            String reason, boolean reversed) {
    }

    private final PayDb db;

    public DeductionStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    private static final String SELECT = """
            select o.id, o.employment_id, o.legal_entity_id, o.order_type, o.component_id, c.code as component_code,
                   c.name as component_name, o.amount_type, o.amount, o.pct, o.cap_pct, o.total_amount,
                   o.recovered_amount, o.carried_amount, o.priority, o.from_month, o.to_month, o.source_type,
                   o.source_ref_id, o.reference_no, o.note, o.status, p.employee_no, p.full_name, o.version
              from pay.deduction_order o
              join pay.salary_component c on c.tenant_id = o.tenant_id and c.id = o.component_id
              left join pay.employee_pay_profile p on p.tenant_id = o.tenant_id and p.employment_id = o.employment_id
            """;

    public void insert(NewOrder o) {
        db.jdbc().sql("""
                        insert into pay.deduction_order (tenant_id, id, employment_id, legal_entity_id, order_type,
                               component_id, amount_type, amount, pct, cap_pct, total_amount, priority, from_month,
                               to_month, source_type, source_ref_id, reference_no, note, created_by, updated_by)
                        values (:t, :id, :emp, :le, :type, :component, :at, :amount, :pct, :cap, :total, :prio, :from,
                                :to, :st, :sref, :ref, :note, :by, :by)""")
                .param("t", tenant()).param("id", o.id()).param("emp", o.employmentId())
                .param("le", o.legalEntityId()).param("type", o.orderType()).param("component", o.componentId())
                .param("at", o.amountType()).param("amount", o.amount()).param("pct", o.pct())
                .param("cap", o.capPct()).param("total", o.totalAmount()).param("prio", (short) o.priority())
                .param("from", o.fromMonth()).param("to", o.toMonth()).param("st", o.sourceType())
                .param("sref", o.sourceRefId()).param("ref", o.referenceNo()).param("note", o.note())
                .param("by", actor()).update();
    }

    public Optional<Order> find(UUID id, boolean forUpdate) {
        return db.jdbc().sql(SELECT + " where o.tenant_id = :t and o.id = :id" + (forUpdate ? " for update of o" : ""))
                .param("t", tenant()).param("id", id).query(DeductionStore::order).optional();
    }

    public List<Order> list(UUID employmentId, UUID legalEntityId, String status) {
        return db.jdbc().sql(SELECT + """
                         where o.tenant_id = :t
                           and (cast(:emp as uuid) is null or o.employment_id = :emp)
                           and (cast(:le as uuid) is null or o.legal_entity_id = :le)
                           and (cast(:st as text) is null or o.status = :st)
                         order by o.from_month desc, o.priority, o.id""")
                .param("t", tenant()).param("emp", employmentId).param("le", legalEntityId).param("st", status)
                .query(DeductionStore::order).list();
    }

    /** ACTIVE orders in force in the month, or past their end with a carried part still to recover. */
    public List<Order> recoverable(UUID employmentId, LocalDate month) {
        return db.jdbc().sql(SELECT + """
                         where o.tenant_id = :t and o.employment_id = :emp and o.status = 'ACTIVE'
                           and o.from_month <= :m and (o.to_month is null or o.to_month >= :m or o.carried_amount > 0)
                         order by o.priority, o.id""")
                .param("t", tenant()).param("emp", employmentId).param("m", month).query(DeductionStore::order)
                .list();
    }

    /** Changes the editable terms under optimistic locking. */
    public boolean update(UUID id, int version, BigDecimal amount, BigDecimal pct, BigDecimal capPct,
            BigDecimal totalAmount, int priority, LocalDate toMonth, String note) {
        return db.jdbc().sql("""
                        update pay.deduction_order set amount = :amount, pct = :pct, cap_pct = :cap,
                               total_amount = :total, priority = :prio, to_month = :to, note = :note,
                               version = version + 1, updated_by = :by
                         where tenant_id = :t and id = :id and version = :v""")
                .param("amount", amount).param("pct", pct).param("cap", capPct).param("total", totalAmount)
                .param("prio", (short) priority).param("to", toMonth).param("note", note).param("by", actor())
                .param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    public boolean setStatus(UUID id, int version, String status) {
        return db.jdbc().sql("""
                        update pay.deduction_order set status = :s, version = version + 1, updated_by = :by
                         where tenant_id = :t and id = :id and version = :v""")
                .param("s", status).param("by", actor()).param("t", tenant()).param("id", id).param("v", version)
                .update() == 1;
    }

    /** The recording of a run (or its reversal): recovered and carried amounts and the status. */
    public void applyRecovery(UUID id, BigDecimal recovered, BigDecimal carried, String status) {
        db.jdbc().sql("""
                        update pay.deduction_order set recovered_amount = :r, carried_amount = :c, status = :s,
                               version = version + 1, updated_by = :by
                         where tenant_id = :t and id = :id""")
                .param("r", recovered).param("c", carried).param("s", status).param("by", actor())
                .param("t", tenant()).param("id", id).update();
    }

    /** A tenant component by code: {@code [id, component_type, status]}. */
    public Optional<Object[]> component(String code) {
        return db.jdbc().sql("""
                        select id, component_type, status from pay.salary_component where tenant_id = :t and code = :c""")
                .param("t", tenant()).param("c", code)
                .query((rs, n) -> new Object[] {rs.getObject("id", UUID.class), rs.getString("component_type"),
                        rs.getString("status")})
                .optional();
    }

    // =============================================================================================== recoveries

    public void insertRecovery(UUID orderId, UUID runId, UUID employmentId, LocalDate month, BigDecimal due,
            BigDecimal recovered, BigDecimal carried, BigDecimal carriedBefore, String statusBefore, String reason) {
        db.jdbc().sql("""
                        insert into pay.deduction_recovery (tenant_id, deduction_order_id, run_id, employment_id,
                               period_month, due_amount, recovered_amount, carried_amount, carried_before,
                               status_before, reason, created_by)
                        values (:t, :o, :run, :emp, :m, :due, :rec, :car, :before, :sb, :reason, :by)""")
                .param("t", tenant()).param("o", orderId).param("run", runId).param("emp", employmentId)
                .param("m", month).param("due", due).param("rec", recovered).param("car", carried)
                .param("before", carriedBefore).param("sb", statusBefore).param("reason", reason)
                .param("by", actor()).update();
    }

    private static final String RECOVERY = """
            select id, deduction_order_id, run_id, employment_id, period_month, due_amount, recovered_amount,
                   carried_amount, carried_before, status_before, reason, reversed_at is not null as reversed
              from pay.deduction_recovery""";

    public List<Recovery> recoveries(UUID orderId) {
        return db.jdbc().sql(RECOVERY + " where tenant_id = :t and deduction_order_id = :o order by created_at, id")
                .param("t", tenant()).param("o", orderId).query(DeductionStore::recovery).list();
    }

    /** The current (not reversed) recoveries of a run. */
    public List<Recovery> ofRun(UUID runId) {
        return db.jdbc().sql(RECOVERY + " where tenant_id = :t and run_id = :run and reversed_at is null"
                        + " order by created_at, id")
                .param("t", tenant()).param("run", runId).query(DeductionStore::recovery).list();
    }

    public void reverse(UUID recoveryId) {
        db.jdbc().sql("update pay.deduction_recovery set reversed_at = now() where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", recoveryId).update();
    }

    // ================================================================================================= mapping

    private static Order order(ResultSet rs, int n) throws SQLException {
        return new Order(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getString("order_type"),
                rs.getObject("component_id", UUID.class), rs.getString("component_code"),
                rs.getString("component_name"), rs.getString("amount_type"), rs.getBigDecimal("amount"),
                rs.getBigDecimal("pct"), rs.getBigDecimal("cap_pct"), rs.getBigDecimal("total_amount"),
                rs.getBigDecimal("recovered_amount"), rs.getBigDecimal("carried_amount"), rs.getInt("priority"),
                rs.getObject("from_month", LocalDate.class), rs.getObject("to_month", LocalDate.class),
                rs.getString("source_type"), rs.getObject("source_ref_id", UUID.class),
                rs.getString("reference_no"), rs.getString("note"), rs.getString("status"),
                rs.getString("employee_no"), rs.getString("full_name"), rs.getInt("version"));
    }

    private static Recovery recovery(ResultSet rs, int n) throws SQLException {
        return new Recovery(rs.getObject("id", UUID.class), rs.getObject("deduction_order_id", UUID.class),
                rs.getObject("run_id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("period_month", LocalDate.class), rs.getBigDecimal("due_amount"),
                rs.getBigDecimal("recovered_amount"), rs.getBigDecimal("carried_amount"),
                rs.getBigDecimal("carried_before"), rs.getString("status_before"), rs.getString("reason"),
                rs.getBoolean("reversed"));
    }
}
