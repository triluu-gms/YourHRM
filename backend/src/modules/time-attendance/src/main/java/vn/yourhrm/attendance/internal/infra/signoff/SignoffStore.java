package vn.yourhrm.attendance.internal.infra.signoff;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.ScopePredicate.Columns;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** Timesheet confirmations (BR-ATT-077) and sign-offs (BR-ATT-078). */
@Component
public class SignoffStore {

    public record Confirmation(UUID id, UUID periodId, UUID employmentId, UUID legalEntityId, UUID orgUnitId,
            String status, String comment, List<UUID> correctionIds, Instant answeredAt) {
    }

    public record Signoff(UUID id, UUID periodId, UUID legalEntityId, UUID orgUnitId, String status, String comment,
            int employeeCount, int openExceptions, int openRequests, int disputedCount, Instant signedAt,
            UUID signedBy, Instant revokedAt, String revokeReason) {
    }

    /** An org unit with computed days in the period, and how much is still open there. */
    public record UnitState(UUID orgUnitId, int employees, int openExceptions, int openRequests, int disputed) {
    }

    private final AttDb db;

    public SignoffStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------ confirmation

    public Optional<Confirmation> confirmation(UUID periodId, UUID employmentId) {
        return db.jdbc().sql("""
                        select id, period_id, employment_id, legal_entity_id, org_unit_id, status, comment,
                               correction_ids, answered_at
                          from att.timesheet_confirmation where tenant_id = :t and period_id = :p
                           and employment_id = :e""")
                .param("t", tenant()).param("p", periodId).param("e", employmentId).query(SignoffStore::confirmation)
                .optional();
    }

    public List<Confirmation> confirmations(UUID periodId, ScopePredicate scope) {
        SqlFragment f = scope.toSql(new Columns("legal_entity_id", "org_unit_id", null, "employment_id"), "sc");
        return db.jdbc().sql("""
                        select id, period_id, employment_id, legal_entity_id, org_unit_id, status, comment,
                               correction_ids, answered_at
                          from att.timesheet_confirmation where tenant_id = :t and period_id = :p and """ + " "
                        + f.sql() + " order by answered_at")
                .param("t", tenant()).param("p", periodId).params(f.params()).query(SignoffStore::confirmation)
                .list();
    }

    public void upsertConfirmation(UUID periodId, UUID employmentId, UUID legalEntityId, UUID orgUnitId,
            String status, String comment, List<UUID> correctionIds) {
        db.jdbc().sql("""
                        insert into att.timesheet_confirmation (tenant_id, id, period_id, employment_id,
                               legal_entity_id, org_unit_id, status, comment, correction_ids, answered_by)
                        values (:t, :id, :p, :e, :le, :ou, :s, :c, cast(:ids as uuid[]), :by)
                        on conflict (tenant_id, period_id, employment_id) do update
                           set status = excluded.status, comment = excluded.comment,
                               correction_ids = excluded.correction_ids, org_unit_id = excluded.org_unit_id,
                               answered_at = now(), answered_by = excluded.answered_by, updated_at = now(),
                               version = att.timesheet_confirmation.version + 1""")
                .param("t", tenant()).param("id", Ids.newId()).param("p", periodId).param("e", employmentId)
                .param("le", legalEntityId).param("ou", orgUnitId).param("s", status).param("c", comment)
                .param("ids", correctionIds.toArray(UUID[]::new)).param("by", actor()).update();
    }

    private static Confirmation confirmation(ResultSet rs, int n) throws SQLException {
        java.sql.Array a = rs.getArray("correction_ids");
        List<UUID> ids = a == null ? List.of() : Arrays.asList((UUID[]) a.getArray());
        return new Confirmation(rs.getObject("id", UUID.class), rs.getObject("period_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("org_unit_id", UUID.class), rs.getString("status"), rs.getString("comment"), ids,
                instant(rs.getTimestamp("answered_at")));
    }

    // ------------------------------------------------------------------------------------------------ sign-off

    private static final String SIGNOFF_COLUMNS = """
            select id, period_id, legal_entity_id, org_unit_id, status, comment, employee_count, open_exceptions,
                   open_requests, disputed_count, signed_at, signed_by, revoked_at, revoke_reason
              from att.timesheet_signoff""";

    public List<Signoff> signoffs(UUID periodId) {
        return db.jdbc().sql(SIGNOFF_COLUMNS + " where tenant_id = :t and period_id = :p order by org_unit_id")
                .param("t", tenant()).param("p", periodId).query(SignoffStore::signoff).list();
    }

    public Optional<Signoff> signoff(UUID id) {
        return db.jdbc().sql(SIGNOFF_COLUMNS + " where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", id).query(SignoffStore::signoff).optional();
    }

    public Optional<Signoff> signoff(UUID periodId, UUID orgUnitId) {
        return db.jdbc().sql(SIGNOFF_COLUMNS + " where tenant_id = :t and period_id = :p and org_unit_id = :ou")
                .param("t", tenant()).param("p", periodId).param("ou", orgUnitId).query(SignoffStore::signoff)
                .optional();
    }

    public void sign(UUID periodId, UUID legalEntityId, UUID orgUnitId, String comment, UnitState state) {
        db.jdbc().sql("""
                        insert into att.timesheet_signoff (tenant_id, id, period_id, legal_entity_id, org_unit_id,
                               status, comment, employee_count, open_exceptions, open_requests, disputed_count,
                               signed_at, signed_by)
                        values (:t, :id, :p, :le, :ou, 'SIGNED', :c, :n, :x, :r, :d, now(), :by)
                        on conflict (tenant_id, period_id, org_unit_id) do update
                           set status = 'SIGNED', comment = excluded.comment, employee_count = excluded.employee_count,
                               open_exceptions = excluded.open_exceptions, open_requests = excluded.open_requests,
                               disputed_count = excluded.disputed_count, signed_at = now(),
                               signed_by = excluded.signed_by, revoked_at = null, revoked_by = null,
                               revoke_reason = null, updated_at = now(), version = att.timesheet_signoff.version + 1""")
                .param("t", tenant()).param("id", Ids.newId()).param("p", periodId).param("le", legalEntityId)
                .param("ou", orgUnitId).param("c", comment).param("n", state.employees())
                .param("x", state.openExceptions()).param("r", state.openRequests()).param("d", state.disputed())
                .param("by", actor()).update();
    }

    public void revoke(UUID id, String reason) {
        db.jdbc().sql("""
                        update att.timesheet_signoff set status = 'REVOKED', revoked_at = now(), revoked_by = :by,
                               revoke_reason = :r, updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id).param("r", reason).param("by", actor()).update();
    }

    /**
     * Org units with computed days of the legal entity in {@code [from, to]} (days of this period, or not yet
     * attached to one), with employees, open blocking exceptions, pending requests and disputes; optionally one unit.
     */
    public List<UnitState> units(UUID periodId, UUID legalEntityId, LocalDate from, LocalDate to, UUID orgUnitId) {
        return db.jdbc().sql("""
                        select d.org_unit_id, count(distinct d.employment_id),
                               count(*) filter (where d.has_blocking_exception),
                               (select count(*) from att.leave_request r where r.tenant_id = :t
                                   and r.legal_entity_id = :le and r.org_unit_id = d.org_unit_id
                                   and r.status = 'PENDING' and r.start_date <= :to and r.end_date >= :f)
                             + (select count(*) from att.overtime_request o where o.tenant_id = :t
                                   and o.legal_entity_id = :le and o.org_unit_id = d.org_unit_id
                                   and o.status = 'PENDING' and o.work_date between :f and :to)
                             + (select count(*) from att.timesheet_correction c where c.tenant_id = :t
                                   and c.legal_entity_id = :le and c.org_unit_id = d.org_unit_id
                                   and c.status = 'PENDING' and c.work_date between :f and :to),
                               (select count(*) from att.timesheet_confirmation tc where tc.tenant_id = :t
                                   and tc.period_id = :p and tc.org_unit_id = d.org_unit_id
                                   and tc.status = 'DISPUTED')
                          from att.daily_timesheet d
                         where d.tenant_id = :t and d.legal_entity_id = :le and d.work_date between :f and :to
                           and (d.period_id = :p or d.period_id is null) and d.org_unit_id is not null
                           and (cast(:ou as uuid) is null or d.org_unit_id = :ou)
                         group by d.org_unit_id order by d.org_unit_id""")
                .param("t", tenant()).param("p", periodId).param("le", legalEntityId).param("f", from)
                .param("to", to).param("ou", orgUnitId)
                .query((rs, n) -> new UnitState(rs.getObject(1, UUID.class), rs.getInt(2), rs.getInt(3),
                        rs.getInt(4), rs.getInt(5)))
                .list();
    }

    /** An attendance period of the legal entity as the employee sees it. */
    public record PeriodRef(UUID id, LocalDate periodStart, LocalDate periodEnd, String status,
            LocalDate closeDeadline) {
    }

    /** Attendance periods of the legal entity overlapping {@code [from, to]}, newest first. */
    public List<PeriodRef> periods(UUID legalEntityId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select id, period_start, period_end, status, close_deadline from att.attendance_period
                         where tenant_id = :t and legal_entity_id = :le and period_start <= :to and period_end >= :f
                         order by period_start desc""")
                .param("t", tenant()).param("le", legalEntityId).param("f", from).param("to", to)
                .query((rs, n) -> new PeriodRef(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class),
                        rs.getObject(3, LocalDate.class), rs.getString(4), rs.getObject(5, LocalDate.class)))
                .list();
    }

    /** Trips and WFH still PENDING on days of the range (close checklist PENDING_TRIP). */
    public long pendingTrips(UUID legalEntityId, UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select (select count(*) from att.business_trip where tenant_id = :t and legal_entity_id = :le
                                  and status = 'PENDING' and start_date <= :to and end_date >= :f
                                  and (cast(:e as uuid) is null or employment_id = :e))
                             + (select count(*) from att.remote_work_request where tenant_id = :t
                                  and legal_entity_id = :le and status = 'PENDING' and start_date <= :to
                                  and end_date >= :f and (cast(:e as uuid) is null or employment_id = :e))""")
                .param("t", tenant()).param("le", legalEntityId).param("e", employmentId).param("f", from)
                .param("to", to).query(Long.class).single();
    }

    private static Signoff signoff(ResultSet rs, int n) throws SQLException {
        return new Signoff(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getInt(7), rs.getInt(8),
                rs.getInt(9), rs.getInt(10), instant(rs.getTimestamp(11)), rs.getObject(12, UUID.class),
                instant(rs.getTimestamp(13)), rs.getString(14));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
