package vn.yourhrm.attendance.internal.infra.mss;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** Reads of the manager dashboard (BR-ATT-081): today's first punches, shift starts and pending requests. */
@Component
public class MssStore {

    public record ShiftStart(LocalTime start, int graceInMin) {
    }

    /** One pending request of a team member: kind LEAVE, OVERTIME, CORRECTION, TRIP or WFH. */
    public record Pending(String kind, UUID id, UUID employmentId, LocalDate date, UUID workflowInstanceId) {
    }

    private final AttDb db;

    public MssStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /** The first VALID punch (local time) of each employment on {@code date}. */
    public Map<UUID, LocalDateTime> firstPunches(Collection<UUID> employmentIds, LocalDate date) {
        Map<UUID, LocalDateTime> out = new HashMap<>();
        if (employmentIds.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                        select employment_id, min(local_ts) from att.raw_punch
                         where tenant_id = :t and work_date_hint = :d and employment_id in (:e)
                           and validation_status = 'VALID'
                         group by employment_id""")
                .param("t", tenant()).param("d", date).param("e", List.copyOf(employmentIds))
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class), rs.getObject(2, LocalDateTime.class)))
                .list();
        return out;
    }

    public Map<UUID, ShiftStart> shiftStarts(Collection<UUID> shiftIds) {
        Map<UUID, ShiftStart> out = new HashMap<>();
        if (shiftIds.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                        select id, start_time, grace_in_min from att.shift_definition
                         where tenant_id = :t and id in (:s)""")
                .param("t", tenant()).param("s", List.copyOf(shiftIds))
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class),
                        new ShiftStart(rs.getObject(2, LocalTime.class), rs.getInt(3))))
                .list();
        return out;
    }

    /** Requests of the employments still PENDING approval, oldest first. */
    public List<Pending> pending(Collection<UUID> employmentIds) {
        if (employmentIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql("""
                        select 'LEAVE', id, employment_id, start_date, workflow_instance_id, created_at
                          from att.leave_request where tenant_id = :t and employment_id in (:e) and status = 'PENDING'
                        union all
                        select 'OVERTIME', id, employment_id, work_date, workflow_instance_id, created_at
                          from att.overtime_request where tenant_id = :t and employment_id in (:e)
                           and status = 'PENDING'
                        union all
                        select 'CORRECTION', id, employment_id, work_date, workflow_instance_id, created_at
                          from att.timesheet_correction where tenant_id = :t and employment_id in (:e)
                           and status = 'PENDING'
                        union all
                        select 'TRIP', id, employment_id, start_date, workflow_instance_id, created_at
                          from att.business_trip where tenant_id = :t and employment_id in (:e) and status = 'PENDING'
                        union all
                        select 'WFH', id, employment_id, start_date, workflow_instance_id, created_at
                          from att.remote_work_request where tenant_id = :t and employment_id in (:e)
                           and status = 'PENDING'
                         order by 6, 2""")
                .param("t", tenant()).param("e", List.copyOf(employmentIds))
                .query((rs, n) -> new Pending(rs.getString(1), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class), rs.getObject(5, UUID.class)))
                .list();
    }
}
