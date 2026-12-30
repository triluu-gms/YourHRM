package vn.yourhrm.payroll.internal.infra.sidebt;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the SI liabilities (BR-PAY-049): {@code pay.si_debt_payment}, {@code pay.si_debt_employee},
 * {@code pay.si_debt_recovery}, and the month totals of the SI history and of the retroactive adjustments. Runs inside
 * the caller's Payroll transaction.
 */
@Component
public class SiDebtStore {

    public record Payment(UUID id, UUID legalEntityId, LocalDate contributionMonth, LocalDate paidOn,
            BigDecimal amount, String reference, String note, String status, String cancelReason, int version) {
    }

    public record EmployeeDebt(UUID id, UUID legalEntityId, UUID employmentId, UUID personId, LocalDate originMonth,
            BigDecimal owed, BigDecimal recovered, String status, String source, UUID sourceRunId, String note,
            int version) {
    }

    /** {@code kind} MANUAL, RUN (deducted by an approved run) or REVERSAL (that run was unlocked / reversed). */
    public record Recovery(UUID id, UUID debtId, BigDecimal amount, LocalDate recoveredOn, UUID runId, String note,
            String kind, UUID reversesId) {
    }

    /** Employee and employer totals of a month. */
    public record Totals(BigDecimal employee, BigDecimal employer) {
    }

    private final PayDb db;

    public SiDebtStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------------ totals

    /** Current SI rows of the legal entity (SI, HI, UI, OA_OD) by month: employee / employer totals. */
    public Map<LocalDate, Totals> payable(UUID legalEntityId, LocalDate from, LocalDate to) {
        Map<LocalDate, Totals> out = new LinkedHashMap<>();
        db.jdbc().sql("""
                        select contribution_month, coalesce(sum(ee_amount), 0) as ee, coalesce(sum(er_amount), 0) as er
                          from pay.si_contribution
                         where tenant_id = :t and legal_entity_id = :le and superseded_at is null
                           and insurance_type in ('SI', 'HI', 'UI', 'OA_OD') and status = 'CONTRIBUTE'
                           and contribution_month between :f and :to
                         group by contribution_month order by contribution_month""")
                .param("t", tenant()).param("le", legalEntityId).param("f", from).param("to", to)
                .query((rs, n) -> out.put(rs.getObject("contribution_month", LocalDate.class),
                        new Totals(rs.getBigDecimal("ee"), rs.getBigDecimal("er"))))
                .list();
        return out;
    }

    public Map<LocalDate, BigDecimal> paid(UUID legalEntityId, LocalDate from, LocalDate to) {
        return sums("""
                select contribution_month as m, sum(amount) as v from pay.si_debt_payment
                 where tenant_id = :t and legal_entity_id = :le and status = 'ACTIVE'
                   and contribution_month between :f and :to group by contribution_month""", legalEntityId, from, to);
    }

    /** Late-payment interest of the retroactive adjustments (BR-PAY-048) by origin month, not dismissed. */
    public Map<LocalDate, BigDecimal> retroInterest(UUID legalEntityId, LocalDate from, LocalDate to) {
        return sums("""
                select origin_month as m, coalesce(sum(interest_amount), 0) as v from pay.si_retro_adjustment
                 where tenant_id = :t and legal_entity_id = :le and status <> 'DISMISSED'
                   and origin_month between :f and :to group by origin_month""", legalEntityId, from, to);
    }

    /** Open employee arrears (owed - recovered) by origin month. */
    public Map<LocalDate, BigDecimal> arrears(UUID legalEntityId, LocalDate from, LocalDate to) {
        return sums("""
                select origin_month as m, sum(owed_amount - recovered_amount) as v from pay.si_debt_employee
                 where tenant_id = :t and legal_entity_id = :le and status = 'OPEN'
                   and origin_month between :f and :to group by origin_month""", legalEntityId, from, to);
    }

    private Map<LocalDate, BigDecimal> sums(String sql, UUID legalEntityId, LocalDate from, LocalDate to) {
        Map<LocalDate, BigDecimal> out = new LinkedHashMap<>();
        db.jdbc().sql(sql).param("t", tenant()).param("le", legalEntityId).param("f", from).param("to", to)
                .query((rs, n) -> out.put(rs.getObject("m", LocalDate.class), rs.getBigDecimal("v"))).list();
        return out;
    }

    // ------------------------------------------------------------------------------------------------ payments

    public UUID insertPayment(UUID legalEntityId, LocalDate month, LocalDate paidOn, BigDecimal amount,
            String reference, String note) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.si_debt_payment (tenant_id, id, legal_entity_id, contribution_month, paid_on,
                               amount, reference, note, created_by, updated_by)
                        values (:t, :id, :le, :m, :d, :a, :ref, :note, :u, :u)""")
                .param("t", tenant()).param("id", id).param("le", legalEntityId).param("m", month.withDayOfMonth(1))
                .param("d", paidOn).param("a", amount).param("ref", reference).param("note", note)
                .param("u", actor()).update();
        return id;
    }

    private static final String PAYMENT = """
            select id, legal_entity_id, contribution_month, paid_on, amount, reference, note, status, cancel_reason,
                   version from pay.si_debt_payment""";

    public Optional<Payment> payment(UUID id, boolean lock) {
        return db.jdbc().sql(PAYMENT + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(SiDebtStore::payment).optional();
    }

    public List<Payment> payments(UUID legalEntityId, LocalDate from, LocalDate to) {
        return db.jdbc().sql(PAYMENT + " " + """
                         where tenant_id = :t and legal_entity_id = :le and contribution_month between :f and :to
                         order by contribution_month, paid_on, created_at""")
                .param("t", tenant()).param("le", legalEntityId).param("f", from).param("to", to)
                .query(SiDebtStore::payment).list();
    }

    public void cancelPayment(UUID id, String reason) {
        db.jdbc().sql("""
                        update pay.si_debt_payment set status = 'CANCELLED', cancel_reason = :r, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'ACTIVE'""")
                .param("r", reason).param("u", actor()).param("t", tenant()).param("id", id).update();
    }

    // ------------------------------------------------------------------------------------------------ employees

    public UUID insertDebt(UUID legalEntityId, UUID employmentId, UUID personId, LocalDate month, BigDecimal owed,
            String source, UUID sourceRunId, String note) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.si_debt_employee (tenant_id, id, legal_entity_id, employment_id, person_id,
                               origin_month, owed_amount, source, source_run_id, note, created_by, updated_by)
                        values (:t, :id, :le, :e, :p, :m, :o, :s, :r, :note, :u, :u)""")
                .param("t", tenant()).param("id", id).param("le", legalEntityId).param("e", employmentId)
                .param("p", personId).param("m", month.withDayOfMonth(1)).param("o", owed).param("s", source)
                .param("r", sourceRunId).param("note", note).param("u", actor()).update();
        return id;
    }

    private static final String DEBT = """
            select id, legal_entity_id, employment_id, person_id, origin_month, owed_amount, recovered_amount, status,
                   source, source_run_id, note, version from pay.si_debt_employee""";

    public Optional<EmployeeDebt> debt(UUID id, boolean lock) {
        return db.jdbc().sql(DEBT + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(SiDebtStore::debt).optional();
    }

    public List<EmployeeDebt> debts(UUID legalEntityId, UUID employmentId, String status) {
        return db.jdbc().sql(DEBT + " " + """
                         where tenant_id = :t
                           and (cast(:le as uuid) is null or legal_entity_id = :le)
                           and (cast(:e as uuid) is null or employment_id = :e)
                           and (cast(:st as text) is null or status = :st)
                         order by origin_month, employment_id""")
                .param("t", tenant()).param("le", legalEntityId).param("e", employmentId).param("st", status)
                .query(SiDebtStore::debt).list();
    }

    public void recover(UUID debtId, BigDecimal amount, LocalDate on, UUID runId, String note) {
        recover(debtId, amount, on, runId, note, "MANUAL");
    }

    /** @param kind MANUAL (C&amp;B) or RUN (an approved run's deduction, PAY-P2C-01) */
    public void recover(UUID debtId, BigDecimal amount, LocalDate on, UUID runId, String note, String kind) {
        db.jdbc().sql("""
                        insert into pay.si_debt_recovery (tenant_id, id, debt_id, amount, recovered_on, run_id, note,
                               kind, created_by)
                        values (:t, :id, :d, :a, :on, :r, :note, :k, :u)""")
                .param("t", tenant()).param("id", Ids.newId()).param("d", debtId).param("a", amount).param("on", on)
                .param("r", runId).param("note", note).param("k", kind).param("u", actor()).update();
        db.jdbc().sql("""
                        update pay.si_debt_employee
                           set recovered_amount = recovered_amount + :a,
                               status = case when recovered_amount + :a >= owed_amount then 'RECOVERED' else status end,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :d""")
                .param("a", amount).param("u", actor()).param("t", tenant()).param("d", debtId).update();
    }

    public void waive(UUID debtId, String note) {
        db.jdbc().sql("""
                        update pay.si_debt_employee set status = 'WAIVED', note = :n, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :d and status = 'OPEN'""")
                .param("n", note).param("u", actor()).param("t", tenant()).param("d", debtId).update();
    }

    public List<Recovery> recoveries(UUID debtId) {
        return db.jdbc().sql("""
                        select id, debt_id, amount, recovered_on, run_id, note, kind, reverses_id
                          from pay.si_debt_recovery
                         where tenant_id = :t and debt_id = :d order by recovered_on, created_at""")
                .param("t", tenant()).param("d", debtId)
                .query(SiDebtStore::recovery).list();
    }

    /** Every recovery / reversal row written for a run (PAY-P2C-01), oldest first. */
    public List<Recovery> recoveriesOfRun(UUID runId) {
        return db.jdbc().sql("""
                        select id, debt_id, amount, recovered_on, run_id, note, kind, reverses_id
                          from pay.si_debt_recovery
                         where tenant_id = :t and run_id = :r order by created_at, id""")
                .param("t", tenant()).param("r", runId).query(SiDebtStore::recovery).list();
    }

    /**
     * Takes a recovery back (PAY-P2C-01, the run that recovered it was unlocked or reversed): a REVERSAL row, the
     * recovered amount lowered and a RECOVERED arrear OPEN again (a WAIVED one stays WAIVED).
     */
    public void reverseRecovery(Recovery r, LocalDate on, String note) {
        db.jdbc().sql("""
                        insert into pay.si_debt_recovery (tenant_id, id, debt_id, amount, recovered_on, run_id, note,
                               kind, reverses_id, created_by)
                        values (:t, :id, :d, :a, :on, :r, :note, 'REVERSAL', :rev, :u)""")
                .param("t", tenant()).param("id", Ids.newId()).param("d", r.debtId()).param("a", r.amount())
                .param("on", on).param("r", r.runId()).param("note", note).param("rev", r.id()).param("u", actor())
                .update();
        db.jdbc().sql("""
                        update pay.si_debt_employee
                           set recovered_amount = greatest(recovered_amount - :a, 0),
                               status = case when status = 'RECOVERED' then 'OPEN' else status end,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :d""")
                .param("a", r.amount()).param("u", actor()).param("t", tenant()).param("d", r.debtId()).update();
    }

    private static Recovery recovery(ResultSet rs, int n) throws SQLException {
        return new Recovery(rs.getObject("id", UUID.class), rs.getObject("debt_id", UUID.class),
                rs.getBigDecimal("amount"), rs.getObject("recovered_on", LocalDate.class),
                rs.getObject("run_id", UUID.class), rs.getString("note"), rs.getString("kind"),
                rs.getObject("reverses_id", UUID.class));
    }

    private static Payment payment(ResultSet rs, int n) throws SQLException {
        return new Payment(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("contribution_month", LocalDate.class), rs.getObject("paid_on", LocalDate.class),
                rs.getBigDecimal("amount"), rs.getString("reference"), rs.getString("note"), rs.getString("status"),
                rs.getString("cancel_reason"), rs.getInt("version"));
    }

    private static EmployeeDebt debt(ResultSet rs, int n) throws SQLException {
        return new EmployeeDebt(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("origin_month", LocalDate.class), rs.getBigDecimal("owed_amount"),
                rs.getBigDecimal("recovered_amount"), rs.getString("status"), rs.getString("source"),
                rs.getObject("source_run_id", UUID.class), rs.getString("note"), rs.getInt("version"));
    }
}
