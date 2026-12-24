package vn.yourhrm.attendance.internal.infra.toil;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.domain.toil.ToilRules.Lot;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** {@code att.toil_ledger} (BR-ATT-050). Runs inside the caller's T&amp;A transaction. */
@Component
public class ToilStore {

    public record Txn(UUID id, UUID employmentId, LocalDate lotWorkDate, String category, String txnType,
            int quantityMin, int otMinutes, LocalDate txnDate, LocalDate expiresOn, String action, UUID leaveRequestId,
            String reason) {
    }

    public record NewTxn(UUID employmentId, UUID legalEntityId, LocalDate lotWorkDate, String category,
            String txnType, int quantityMin, int otMinutes, LocalDate txnDate, LocalDate expiresOn, String action,
            UUID policySetId, UUID leaveRequestId, String reason) {
    }

    /** An employment with TOIL lots (expiry run). */
    public record Holder(UUID employmentId, UUID legalEntityId) {
    }

    /** A payout (EXPIRE / TERMINATE with action PAY) per date and category: overtime minutes for Payroll. */
    public record Payout(LocalDate txnDate, String category, int otMinutes) {
    }

    private final AttDb db;

    public ToilStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    /** Serialises the TOIL movements of one employment (row-less: lots are sums of append-only rows). */
    public void lock(UUID employmentId) {
        db.jdbc().sql("select pg_advisory_xact_lock(hashtextextended(:k, 50))")
                .param("k", tenant() + ":toil:" + employmentId).query((rs, n) -> 1).list();
    }

    public void insert(NewTxn t) {
        db.jdbc().sql("""
                        insert into att.toil_ledger (tenant_id, employment_id, legal_entity_id, lot_work_date,
                               ot_category, txn_type, quantity_min, ot_minutes, txn_date, expires_on, action,
                               policy_set_id, leave_request_id, reason, created_by)
                        values (:t, :emp, :le, :lot, :cat, :type, :q, :ot, :d, :exp, :action, :ps, :lr, :reason,
                                :actor)""")
                .param("t", tenant()).param("emp", t.employmentId()).param("le", t.legalEntityId())
                .param("lot", t.lotWorkDate()).param("cat", t.category()).param("type", t.txnType())
                .param("q", t.quantityMin()).param("ot", t.otMinutes()).param("d", t.txnDate())
                .param("exp", t.expiresOn()).param("action", t.action()).param("ps", t.policySetId())
                .param("lr", t.leaveRequestId()).param("reason", t.reason()).param("actor", actor()).update();
    }

    /** The lots of an employment: remaining credited and overtime minutes, the expiry of the first EARN row. */
    public List<Lot> lots(UUID employmentId) {
        return db.jdbc().sql("""
                        select lot_work_date, ot_category, sum(quantity_min)::int, sum(ot_minutes)::int,
                               min(expires_on) filter (where txn_type = 'EARN')
                          from att.toil_ledger where tenant_id = :t and employment_id = :emp
                         group by lot_work_date, ot_category
                         order by lot_work_date, ot_category""")
                .param("t", tenant()).param("emp", employmentId)
                .query((rs, n) -> new Lot(rs.getObject(1, LocalDate.class), rs.getString(2), rs.getInt(3),
                        rs.getInt(4), rs.getObject(5, LocalDate.class)))
                .list();
    }

    /** Sum of the EARN rows of one lot: credited and overtime minutes. */
    public int[] earned(UUID employmentId, LocalDate workDate, String category) {
        return db.jdbc().sql("""
                        select coalesce(sum(quantity_min), 0)::int, coalesce(sum(ot_minutes), 0)::int
                          from att.toil_ledger
                         where tenant_id = :t and employment_id = :emp and lot_work_date = :d and ot_category = :c
                           and txn_type = 'EARN'""")
                .param("t", tenant()).param("emp", employmentId).param("d", workDate).param("c", category)
                .query((rs, n) -> new int[] {rs.getInt(1), rs.getInt(2)}).single();
    }

    /** Categories of a work date with EARN rows. */
    public List<String> earnedCategories(UUID employmentId, LocalDate workDate) {
        return db.jdbc().sql("""
                        select distinct ot_category from att.toil_ledger
                         where tenant_id = :t and employment_id = :emp and lot_work_date = :d and txn_type = 'EARN'""")
                .param("t", tenant()).param("emp", employmentId).param("d", workDate).query(String.class).list();
    }

    public List<Txn> ledger(UUID employmentId) {
        return db.jdbc().sql("""
                        select id, employment_id, lot_work_date, ot_category, txn_type, quantity_min, ot_minutes,
                               txn_date, expires_on, action, leave_request_id, reason
                          from att.toil_ledger where tenant_id = :t and employment_id = :emp
                         order by txn_date, id""")
                .param("t", tenant()).param("emp", employmentId)
                .query((rs, n) -> new Txn(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5), rs.getInt(6),
                        rs.getInt(7), rs.getObject(8, LocalDate.class), rs.getObject(9, LocalDate.class),
                        rs.getString(10), rs.getObject(11, UUID.class), rs.getString(12)))
                .list();
    }

    /** The rows of one TOIL leave request: its TAKE rows and the ADJUST rows that gave minutes back. */
    public List<Txn> forRequest(UUID leaveRequestId) {
        return db.jdbc().sql("""
                        select id, employment_id, lot_work_date, ot_category, txn_type, quantity_min, ot_minutes,
                               txn_date, expires_on, action, leave_request_id, reason
                          from att.toil_ledger where tenant_id = :t and leave_request_id = :r
                         order by lot_work_date desc, ot_category, id""")
                .param("t", tenant()).param("r", leaveRequestId)
                .query((rs, n) -> new Txn(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5), rs.getInt(6),
                        rs.getInt(7), rs.getObject(8, LocalDate.class), rs.getObject(9, LocalDate.class),
                        rs.getString(10), rs.getObject(11, UUID.class), rs.getString(12)))
                .list();
    }

    /** Whether a TOIL leave request already took its minutes (idempotency). */
    public boolean taken(UUID leaveRequestId) {
        return db.jdbc().sql("""
                        select exists (select 1 from att.toil_ledger
                                        where tenant_id = :t and leave_request_id = :r and txn_type = 'TAKE')""")
                .param("t", tenant()).param("r", leaveRequestId).query(Boolean.class).single();
    }

    /** Employments with a lot expired before {@code date} that still has minutes left. */
    public List<Holder> withExpiredLots(LocalDate date) {
        return db.jdbc().sql("""
                        select employment_id, (array_agg(legal_entity_id order by created_at desc))[1]
                          from (select employment_id, legal_entity_id, created_at, lot_work_date, ot_category,
                                       sum(quantity_min) over (partition by employment_id, lot_work_date, ot_category) as rem,
                                       min(expires_on) filter (where txn_type = 'EARN')
                                           over (partition by employment_id, lot_work_date, ot_category) as exp
                                  from att.toil_ledger where tenant_id = :t) x
                         where rem > 0 and exp < :d
                         group by employment_id""")
                .param("t", tenant()).param("d", date)
                .query((rs, n) -> new Holder(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))).list();
    }

    /** PAY payouts of an employment dated in [from, to], per date and category (Attendance Result, BRD §7.3 #8). */
    public List<Payout> payouts(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select txn_date, ot_category, -sum(ot_minutes)::int from att.toil_ledger
                         where tenant_id = :t and employment_id = :emp and txn_type in ('EXPIRE','TERMINATE')
                           and action = 'PAY' and txn_date between :f and :to
                         group by txn_date, ot_category order by txn_date, ot_category""")
                .param("t", tenant()).param("emp", employmentId).param("f", from).param("to", to)
                .query((rs, n) -> new Payout(rs.getObject(1, LocalDate.class), rs.getString(2), rs.getInt(3)))
                .list();
    }

    /** Sets the TOIL part of the day's overtime result rows (0 for the categories not named). */
    public void setResultToil(UUID employmentId, LocalDate workDate, java.util.Map<String, Integer> toilByCategory) {
        db.jdbc().sql("""
                        update att.overtime_result set toil_minutes = 0, updated_at = now()
                         where tenant_id = :t and employment_id = :emp and work_date = :d and toil_minutes <> 0""")
                .param("t", tenant()).param("emp", employmentId).param("d", workDate).update();
        toilByCategory.forEach((c, m) -> db.jdbc().sql("""
                        update att.overtime_result set toil_minutes = least(:m, paid_minutes), updated_at = now()
                         where tenant_id = :t and employment_id = :emp and work_date = :d and ot_category = :c""")
                .param("m", m).param("t", tenant()).param("emp", employmentId).param("d", workDate).param("c", c)
                .update());
    }

    // Dev3 ta-p2-r2 (D-ta-dev3-11)
    /**
     * Leavers of the legal entity (last working day in [from, to] in {@code att.ext_hr_employment}) with a TOIL lot that
     * still has minutes left, optionally one employment only: the close checklist item TOIL_UNSETTLED.
     */
    public long unsettledLeavers(UUID legalEntityId, LocalDate from, LocalDate to, UUID employmentId) {
        return db.jdbc().sql("""
                        select count(distinct l.employment_id)
                          from (select employment_id, sum(quantity_min) as rem,
                                       (array_agg(legal_entity_id order by created_at desc))[1] as le
                                  from att.toil_ledger
                                 where tenant_id = :t and (cast(:emp as uuid) is null or employment_id = :emp)
                                 group by employment_id, lot_work_date, ot_category) l
                          join att.ext_hr_employment e on e.tenant_id = :t and e.employment_id = l.employment_id
                         where l.rem > 0 and l.le = :le
                           and coalesce(e.last_working_date, e.termination_date) between :f and :to""")
                .param("t", tenant()).param("emp", employmentId).param("le", legalEntityId).param("f", from)
                .param("to", to).query(Long.class).single();
    }
    // end Dev3 ta-p2-r2

    // Dev3 ta-p2-r3 (D-ta-r2-dev3-03)
    /** The last working day the TOIL of the employment was settled on (latest TERMINATE row), if it was. */
    public java.util.Optional<LocalDate> settledOn(UUID employmentId) {
        return db.jdbc().sql("""
                        select max(txn_date) from att.toil_ledger
                         where tenant_id = :t and employment_id = :emp and txn_type = 'TERMINATE'""")
                .param("t", tenant()).param("emp", employmentId).query(LocalDate.class).list().stream()
                .filter(java.util.Objects::nonNull).findFirst();
    }
    // end Dev3 ta-p2-r3
}
