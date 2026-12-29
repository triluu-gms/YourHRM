package vn.yourhrm.attendance.internal.infra.escalation;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** Pending requests to escalate before the close and the escalation log (BR-ATT-084). */
@Component
public class EscalationStore {

    /** An attendance period still open, with its close deadline (null when Payroll gave none). */
    public record OpenPeriod(UUID id, UUID legalEntityId, LocalDate periodStart, LocalDate periodEnd,
            LocalDate closeDeadline) {
    }

    /** A request pending approval on days of a period, not escalated for it yet. */
    public record Candidate(String kind, UUID id, UUID employmentId, UUID workflowInstanceId, Instant createdAt) {
    }

    public record Logged(UUID id, UUID periodId, String subjectKind, UUID subjectId, UUID employmentId,
            UUID workflowInstanceId, int tasksMoved, Instant pendingSince, String triggeredBy, Instant createdAt) {
    }

    private final AttDb db;

    public EscalationStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    public List<OpenPeriod> openPeriods(UUID legalEntityId) {
        return db.jdbc().sql("""
                        select id, legal_entity_id, period_start, period_end, close_deadline from att.attendance_period
                         where tenant_id = :t and status in ('OPEN','IN_REVIEW')
                           and (cast(:le as uuid) is null or legal_entity_id = :le)
                         order by period_start, id""")
                .param("t", tenant()).param("le", legalEntityId)
                .query((rs, n) -> new OpenPeriod(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, LocalDate.class), rs.getObject(4, LocalDate.class),
                        rs.getObject(5, LocalDate.class)))
                .list();
    }

    /** Requests of the legal entity PENDING since {@code filedBefore} on days of {@code [from, to]}, not yet logged. */
    public List<Candidate> candidates(UUID periodId, UUID legalEntityId, LocalDate from, LocalDate to,
            Instant filedBefore) {
        return db.jdbc().sql("""
                        select * from (
                        select 'LEAVE' as kind, id, employment_id, workflow_instance_id, created_at from att.leave_request
                         where tenant_id = :t and legal_entity_id = :le and status = 'PENDING'
                           and start_date <= :to and end_date >= :f
                        union all
                        select 'OVERTIME', id, employment_id, workflow_instance_id, created_at from att.overtime_request
                         where tenant_id = :t and legal_entity_id = :le and status = 'PENDING'
                           and work_date between :f and :to
                        union all
                        select 'CORRECTION', id, employment_id, workflow_instance_id, created_at
                          from att.timesheet_correction
                         where tenant_id = :t and legal_entity_id = :le and status = 'PENDING'
                           and work_date between :f and :to
                        union all
                        select 'TRIP', id, employment_id, workflow_instance_id, created_at from att.business_trip
                         where tenant_id = :t and legal_entity_id = :le and status = 'PENDING'
                           and start_date <= :to and end_date >= :f
                        union all
                        select 'WFH', id, employment_id, workflow_instance_id, created_at from att.remote_work_request
                         where tenant_id = :t and legal_entity_id = :le and status = 'PENDING'
                           and start_date <= :to and end_date >= :f) x
                         where x.workflow_instance_id is not null and x.created_at <= :before
                           and not exists (select 1 from att.escalation_log l where l.tenant_id = :t
                                            and l.period_id = :p and l.workflow_instance_id = x.workflow_instance_id)
                         order by x.created_at, x.id""")
                .param("t", tenant()).param("le", legalEntityId).param("f", from).param("to", to)
                .param("p", periodId).param("before", Timestamp.from(filedBefore))
                .query((rs, n) -> new Candidate(rs.getString(1), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getTimestamp(5).toInstant()))
                .list();
    }

    /** Logs one escalation; false when another run logged it first. */
    public boolean log(UUID periodId, UUID legalEntityId, Candidate c, int moved, String triggeredBy) {
        return db.jdbc().sql("""
                        insert into att.escalation_log (tenant_id, id, period_id, legal_entity_id, subject_kind,
                               subject_id, employment_id, workflow_instance_id, tasks_moved, pending_since,
                               triggered_by, created_by)
                        values (:t, :id, :p, :le, :k, :s, :e, :w, :m, :since, :tr, :by)
                        on conflict (tenant_id, period_id, workflow_instance_id) do nothing""")
                .param("t", tenant()).param("id", Ids.newId()).param("p", periodId).param("le", legalEntityId)
                .param("k", c.kind()).param("s", c.id()).param("e", c.employmentId())
                .param("w", c.workflowInstanceId()).param("m", moved).param("since", Timestamp.from(c.createdAt()))
                .param("tr", triggeredBy).param("by", TenantContext.current().userAccountId()).update() == 1;
    }

    public List<Logged> ofPeriod(UUID periodId) {
        return db.jdbc().sql("""
                        select id, period_id, subject_kind, subject_id, employment_id, workflow_instance_id,
                               tasks_moved, pending_since, triggered_by, created_at
                          from att.escalation_log where tenant_id = :t and period_id = :p order by created_at, id""")
                .param("t", tenant()).param("p", periodId)
                .query((rs, n) -> new Logged(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class),
                        rs.getObject(6, UUID.class), rs.getInt(7), rs.getTimestamp(8).toInstant(), rs.getString(9),
                        rs.getTimestamp(10).toInstant()))
                .list();
    }
}
