package vn.yourhrm.attendance.internal.infra.leave;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** {@code att.leave_cancellation} and the end-date change of an approved leave request (BR-ATT-066). */
@Component
public class LeaveCancellationStore {

    /** One cancel / shorten of an approved leave. */
    public record Cancellation(UUID id, UUID leaveRequestId, UUID employmentId, UUID legalEntityId, String action,
            String actorRole, String reason, LocalDate oldEndDate, String oldEndPart, LocalDate newEndDate,
            String newEndPart, BigDecimal oldDurationDays, BigDecimal newDurationDays, BigDecimal refundedDays,
            boolean retro, Instant createdAt, UUID createdBy) {
    }

    private final AttDb db;

    public LeaveCancellationStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    public UUID insert(Cancellation c) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into att.leave_cancellation (tenant_id, id, leave_request_id, employment_id,
                               legal_entity_id, action, actor_role, reason, old_end_date, old_end_part, new_end_date,
                               new_end_part, old_duration_days, new_duration_days, refunded_days, retro, created_by)
                        values (:t, :id, :r, :e, :le, :a, :role, :reason, :oe, :op, :ne, :np, :od, :nd, :ref, :retro,
                               :by)""")
                .param("t", tenant()).param("id", id).param("r", c.leaveRequestId()).param("e", c.employmentId())
                .param("le", c.legalEntityId()).param("a", c.action()).param("role", c.actorRole())
                .param("reason", c.reason()).param("oe", c.oldEndDate()).param("op", c.oldEndPart())
                .param("ne", c.newEndDate()).param("np", c.newEndPart()).param("od", c.oldDurationDays())
                .param("nd", c.newDurationDays()).param("ref", c.refundedDays()).param("retro", c.retro())
                .param("by", TenantContext.current().userAccountId()).update();
        return id;
    }

    public List<Cancellation> ofRequest(UUID requestId) {
        return db.jdbc().sql("""
                        select id, leave_request_id, employment_id, legal_entity_id, action, actor_role, reason,
                               old_end_date, old_end_part, new_end_date, new_end_part, old_duration_days,
                               new_duration_days, refunded_days, retro, created_at, created_by
                          from att.leave_cancellation where tenant_id = :t and leave_request_id = :r
                         order by created_at, id""")
                .param("t", tenant()).param("r", requestId)
                .query((rs, n) -> new Cancellation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getObject(8, LocalDate.class), rs.getString(9),
                        rs.getObject(10, LocalDate.class), rs.getString(11), rs.getBigDecimal(12),
                        rs.getBigDecimal(13), rs.getBigDecimal(14), rs.getBoolean(15),
                        rs.getTimestamp(16).toInstant(), rs.getObject(17, UUID.class)))
                .list();
    }

    /** Shortens an APPROVED request: new end date, end part and duration; false when it is no longer APPROVED. */
    public boolean shorten(UUID requestId, LocalDate newEnd, String newEndPart, BigDecimal newDuration) {
        return db.jdbc().sql("""
                        update att.leave_request set end_date = :d, end_part = :p, duration_days = :q,
                               updated_at = now(), updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'APPROVED'""")
                .param("t", tenant()).param("id", requestId).param("d", newEnd).param("p", newEndPart)
                .param("q", newDuration).param("by", TenantContext.current().userAccountId()).update() == 1;
    }

    // Dev4 ta-p2-r2 (D-ta-dev4-01)
    /**
     * The line manager's employment of the employee on {@code on} (People reporting line, projected in
     * {@code att.ext_hr_assignment}): the PRIMARY line first, else any line; else the latest line known before.
     */
    public java.util.Optional<UUID> managerEmployment(UUID employmentId, LocalDate on) {
        return db.jdbc().sql("""
                        select manager_employment_id from att.ext_hr_assignment
                         where tenant_id = :t and employment_id = :e and manager_employment_id is not null
                           and valid_from <= :d
                         order by (valid_during @> cast(:d as date)) desc, (assignment_type = 'PRIMARY') desc,
                                  valid_from desc
                         limit 1""")
                .param("t", tenant()).param("e", employmentId).param("d", on).query(UUID.class).optional();
    }
    // end Dev4 ta-p2-r2
}
