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
            String status, String comment, List<UUID> correctionIds, Instant answeredAt, Instant disputeClosedAt,
            String disputeCloseReason, UUID disputeClosedBy, String disputeClosedByName) {

        // Dev4 ta-p2-r4 (D-ta-r3-dev4-02): who closed the dispute (user account id and its display name for HR)
        /** Dev4 ta-p2-r3 shape: the closure without its author. */
        public Confirmation(UUID id, UUID periodId, UUID employmentId, UUID legalEntityId, UUID orgUnitId,
                String status, String comment, List<UUID> correctionIds, Instant answeredAt, Instant disputeClosedAt,
                String disputeCloseReason) {
            this(id, periodId, employmentId, legalEntityId, orgUnitId, status, comment, correctionIds, answeredAt,
                    disputeClosedAt, disputeCloseReason, null, null);
        }

        /** The same answer with the display name of the user who closed the dispute. */
        public Confirmation withClosedByName(String name) {
            return new Confirmation(id, periodId, employmentId, legalEntityId, orgUnitId, status, comment,
                    correctionIds, answeredAt, disputeClosedAt, disputeCloseReason, disputeClosedBy, name);
        }
        // end Dev4 ta-p2-r4

        /** Dev4 ta-p2-r3: the answer without the dispute closure (callers of the round-2 shape). */
        public Confirmation(UUID id, UUID periodId, UUID employmentId, UUID legalEntityId, UUID orgUnitId,
                String status, String comment, List<UUID> correctionIds, Instant answeredAt) {
            this(id, periodId, employmentId, legalEntityId, orgUnitId, status, comment, correctionIds, answeredAt,
                    null, null, null, null);
        }
    }

    public record Signoff(UUID id, UUID periodId, UUID legalEntityId, UUID orgUnitId, String status, String comment,
            int employeeCount, int openExceptions, int openRequests, int disputedCount, Instant signedAt,
            UUID signedBy, Instant revokedAt, String revokeReason, boolean autoRevoked) {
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
                               correction_ids, answered_at, dispute_closed_at, dispute_close_reason, dispute_closed_by
                          from att.timesheet_confirmation where tenant_id = :t and period_id = :p
                           and employment_id = :e""")
                .param("t", tenant()).param("p", periodId).param("e", employmentId).query(SignoffStore::confirmation)
                .optional();
    }

    public List<Confirmation> confirmations(UUID periodId, ScopePredicate scope) {
        SqlFragment f = scope.toSql(new Columns("legal_entity_id", "org_unit_id", null, "employment_id"), "sc");
        return db.jdbc().sql("""
                        select id, period_id, employment_id, legal_entity_id, org_unit_id, status, comment,
                               correction_ids, answered_at, dispute_closed_at, dispute_close_reason, dispute_closed_by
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
                               dispute_closed_at = null, dispute_closed_by = null, dispute_close_reason = null,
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
                instant(rs.getTimestamp("answered_at")), instant(rs.getTimestamp("dispute_closed_at")),
                rs.getString("dispute_close_reason"), rs.getObject("dispute_closed_by", UUID.class), null);
    }

    // ------------------------------------------------------------------------------------------------ sign-off

    private static final String SIGNOFF_COLUMNS = """
            select id, period_id, legal_entity_id, org_unit_id, status, comment, employee_count, open_exceptions,
                   open_requests, disputed_count, signed_at, signed_by, revoked_at, revoke_reason, auto_revoked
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
                               revoke_reason = null, auto_revoked = false, summary_hash = null, updated_at = now(),
                               version = att.timesheet_signoff.version + 1""")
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
            LocalDate closeDeadline, UUID legalEntityId) {

        public PeriodRef(UUID id, LocalDate periodStart, LocalDate periodEnd, String status, LocalDate closeDeadline) {
            this(id, periodStart, periodEnd, status, closeDeadline, null); // Dev4 ta-p2-r2: legal entity optional
        }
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

    // Dev4 ta-p2-r2 (D-ta-dev4-08 / 09) ------------------------------------------------------------------------

    /**
     * The period totals per employment (days, day value, worked / night / absent hours, late / early / OT candidate
     * minutes, quantity per code) as canonical jsonb text, for the days of the legal entity in {@code [from, to]}
     * attached to the period (or not yet attached); one employment or one org unit (either may be null).
     */
    public java.util.Map<UUID, String> summaries(UUID periodId, UUID legalEntityId, LocalDate from, LocalDate to,
            UUID employmentId, UUID orgUnitId) {
        java.util.Map<UUID, String> out = new java.util.TreeMap<>();
        db.jdbc().sql("""
                        with d as (
                          select employment_id, day_value, worked_hours, night_hours, absent_hours, late_min,
                                 early_min, ot_candidate_min, codes
                            from att.daily_timesheet
                           where tenant_id = :t and legal_entity_id = :le and work_date between :f and :to
                             and (period_id = :p or period_id is null)
                             and (cast(:e as uuid) is null or employment_id = :e)
                             and (cast(:ou as uuid) is null or org_unit_id = :ou)),
                        c as (
                          select d.employment_id, j->>'code' as code,
                                 trim_scale(coalesce(sum((j->>'qty')::numeric), 0)) as qty
                            from d, jsonb_array_elements(d.codes) j
                           where j->>'code' is not null
                           group by 1, 2)
                        select d.employment_id, jsonb_build_object(
                                 'days', count(*),
                                 'dayValue', trim_scale(coalesce(sum(d.day_value), 0)),
                                 'workedHours', trim_scale(coalesce(sum(d.worked_hours), 0)),
                                 'nightHours', trim_scale(coalesce(sum(d.night_hours), 0)),
                                 'absentHours', trim_scale(coalesce(sum(d.absent_hours), 0)),
                                 'lateMin', coalesce(sum(d.late_min), 0),
                                 'earlyMin', coalesce(sum(d.early_min), 0),
                                 'otCandidateMin', coalesce(sum(d.ot_candidate_min), 0),
                                 'codes', coalesce((select jsonb_object_agg(c.code, c.qty) from c
                                                     where c.employment_id = d.employment_id), '{}'::jsonb))::text
                          from d group by d.employment_id""")
                .param("t", tenant()).param("p", periodId).param("le", legalEntityId).param("f", from)
                .param("to", to).param("e", employmentId).param("ou", orgUnitId)
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class), rs.getString(2))).list();
        return out;
    }

    /** Whether the stored summary of a confirmation equals {@code summary} (jsonb equality, numbers by value). */
    public boolean summaryEquals(UUID confirmationId, String summary) {
        return db.jdbc().sql("""
                        select coalesce(summary = cast(:s as jsonb), false) from att.timesheet_confirmation
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", confirmationId).param("s", summary).query(Boolean.class)
                .optional().orElse(false);
    }

    public void setConfirmationSummary(UUID periodId, UUID employmentId, String summary) {
        db.jdbc().sql("""
                        update att.timesheet_confirmation set summary = cast(:s as jsonb), reconfirm_required_at = null
                         where tenant_id = :t and period_id = :p and employment_id = :e""")
                .param("t", tenant()).param("p", periodId).param("e", employmentId).param("s", summary).update();
    }

    /** CONFIRMED -> RECONFIRM_REQUIRED; false when the answer is no longer CONFIRMED. */
    public boolean requireReconfirmation(UUID confirmationId) {
        return db.jdbc().sql("""
                        update att.timesheet_confirmation set status = 'RECONFIRM_REQUIRED',
                               reconfirm_required_at = now(), updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id and status = 'CONFIRMED'""")
                .param("t", tenant()).param("id", confirmationId).update() > 0;
    }

    public void setSignoffHash(UUID signoffId, String hash) {
        db.jdbc().sql("update att.timesheet_signoff set summary_hash = :h where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", signoffId).param("h", hash).update();
    }

    /** SIGNED -> REVOKED by the system (no user); false when it is no longer SIGNED. */
    public boolean autoRevoke(UUID signoffId, String reason) {
        return db.jdbc().sql("""
                        update att.timesheet_signoff set status = 'REVOKED', revoked_at = now(), revoked_by = null,
                               revoke_reason = :r, auto_revoked = true, updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id and status = 'SIGNED'""")
                .param("t", tenant()).param("id", signoffId).param("r", reason).update() > 0;
    }

    /** A CONFIRMED answer (with its summary) of the employment in an OPEN / IN_REVIEW period overlapping the range. */
    public record ConfirmedAnswer(UUID id, UUID periodId, UUID legalEntityId, LocalDate periodStart,
            LocalDate periodEnd) {
    }

    public List<ConfirmedAnswer> confirmedAnswers(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select c.id, c.period_id, c.legal_entity_id, p.period_start, p.period_end
                          from att.timesheet_confirmation c
                          join att.attendance_period p on p.tenant_id = c.tenant_id and p.id = c.period_id
                         where c.tenant_id = :t and c.employment_id = :e and c.status = 'CONFIRMED'
                           and c.summary is not null and p.status in ('OPEN', 'IN_REVIEW')
                           and p.period_start <= :to and p.period_end >= :f""")
                .param("t", tenant()).param("e", employmentId).param("f", from).param("to", to)
                .query((rs, n) -> new ConfirmedAnswer(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class),
                        rs.getObject(5, LocalDate.class)))
                .list();
    }

    /** A SIGNED sign-off (with its fingerprint) of an org unit where the employment has days in the range. */
    public record SignedUnit(UUID id, UUID periodId, UUID legalEntityId, UUID orgUnitId, UUID signedBy,
            LocalDate periodStart, LocalDate periodEnd) {
    }

    public List<SignedUnit> signedUnitsOf(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select s.id, s.period_id, s.legal_entity_id, s.org_unit_id, s.signed_by, p.period_start,
                               p.period_end
                          from att.timesheet_signoff s
                          join att.attendance_period p on p.tenant_id = s.tenant_id and p.id = s.period_id
                         where s.tenant_id = :t and s.status = 'SIGNED' and s.summary_hash is not null
                           and p.status in ('OPEN', 'IN_REVIEW') and p.period_start <= :to and p.period_end >= :f
                           and exists (select 1 from att.daily_timesheet d where d.tenant_id = s.tenant_id
                                          and d.employment_id = :e and d.legal_entity_id = s.legal_entity_id
                                          and d.org_unit_id = s.org_unit_id
                                          and d.work_date between greatest(:f, p.period_start)
                                                              and least(cast(:to as date), p.period_end))""")
                .param("t", tenant()).param("e", employmentId).param("f", from).param("to", to)
                .query((rs, n) -> new SignedUnit(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class),
                        rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class)))
                .list();
    }

    public String signoffHash(UUID signoffId) {
        return db.jdbc().sql("select summary_hash from att.timesheet_signoff where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", signoffId).query(String.class).optional().orElse(null);
    }

    /**
     * Disputes (BR-ATT-077) of the org unit in the period still being handled: DISPUTED answers with at least one of
     * their correction requests still PENDING, or (Dev4 ta-p2-r3) with no correction request at all (a comment) that
     * HR has not closed yet.
     */
    public long openDisputes(UUID periodId, UUID orgUnitId) {
        return db.jdbc().sql("""
                        select count(*) from att.timesheet_confirmation tc
                         where tc.tenant_id = :t and tc.period_id = :p and tc.org_unit_id = :ou
                           and tc.status = 'DISPUTED'
                           and (exists (select 1 from att.timesheet_correction c where c.tenant_id = tc.tenant_id
                                           and c.id = any(tc.correction_ids) and c.status = 'PENDING')
                                -- Dev4 ta-p2-r3 (D-ta-r2-dev4-02): a comment-only dispute until HR closes it
                                or (cardinality(tc.correction_ids) = 0 and tc.dispute_closed_at is null))""")
                .param("t", tenant()).param("p", periodId).param("ou", orgUnitId).query(Long.class).single();
    }

    /** An OPEN / IN_REVIEW period whose last day is in {@code [from, to]} (confirmation window candidates). */
    public List<PeriodRef> endedOpenPeriods(LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select id, period_start, period_end, status, close_deadline, legal_entity_id
                          from att.attendance_period
                         where tenant_id = :t and status in ('OPEN', 'IN_REVIEW') and period_end between :f and :to
                         order by period_end""")
                .param("t", tenant()).param("f", from).param("to", to)
                .query((rs, n) -> new PeriodRef(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class),
                        rs.getObject(3, LocalDate.class), rs.getString(4), rs.getObject(5, LocalDate.class),
                        rs.getObject(6, UUID.class)))
                .list();
    }

    /**
     * Records the WINDOW_OPEN notice for the employed employees with days of the period not yet told; returns the
     * employments newly recorded (to notify).
     */
    public List<UUID> recordWindowNotices(UUID periodId, UUID legalEntityId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        insert into att.timesheet_confirm_notice (tenant_id, id, period_id, employment_id,
                               legal_entity_id, kind)
                        select :t, sys.uuid_v7(), :p, e.employment_id, :le, 'WINDOW_OPEN'
                          from (select distinct employment_id from att.daily_timesheet
                                 where tenant_id = :t and legal_entity_id = :le and work_date between :f and :to
                                   and (period_id = :p or period_id is null) and day_status <> 'NOT_EMPLOYED') e
                        on conflict (tenant_id, period_id, employment_id, kind) do nothing
                        returning employment_id""")
                .param("t", tenant()).param("p", periodId).param("le", legalEntityId).param("f", from)
                .param("to", to).query(UUID.class).list();
    }
    // end Dev4 ta-p2-r2

    // Dev4 ta-p2-r3 (D-ta-r2-dev4-02 / 03 / 04 / 05) -------------------------------------------------------------

    /** A confirmation by id, locked (HR closing a dispute). */
    public Optional<Confirmation> confirmationForUpdate(UUID id) {
        return db.jdbc().sql("""
                        select id, period_id, employment_id, legal_entity_id, org_unit_id, status, comment,
                               correction_ids, answered_at, dispute_closed_at, dispute_close_reason, dispute_closed_by
                          from att.timesheet_confirmation where tenant_id = :t and id = :id for update""")
                .param("t", tenant()).param("id", id).query(SignoffStore::confirmation).optional();
    }

    /** D-ta-r2-dev4-02: HR closes a comment-only dispute; false when it is no longer an open one. */
    public boolean closeDispute(UUID id, String reason) {
        return db.jdbc().sql("""
                        update att.timesheet_confirmation set dispute_closed_at = now(), dispute_closed_by = :by,
                               dispute_close_reason = :r, updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id and status = 'DISPUTED'
                           and cardinality(correction_ids) = 0 and dispute_closed_at is null""")
                .param("t", tenant()).param("id", id).param("r", reason).param("by", actor()).update() > 0;
    }

    /**
     * D-ta-r2-dev4-03: a DISPUTED answer (with its summary) of the employment in an OPEN / IN_REVIEW period
     * overlapping the range whose dispute filed correction requests and none of them is PENDING any more.
     */
    public List<ConfirmedAnswer> settledDisputes(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select c.id, c.period_id, c.legal_entity_id, p.period_start, p.period_end
                          from att.timesheet_confirmation c
                          join att.attendance_period p on p.tenant_id = c.tenant_id and p.id = c.period_id
                         where c.tenant_id = :t and c.employment_id = :e and c.status = 'DISPUTED'
                           and c.summary is not null and cardinality(c.correction_ids) > 0
                           and p.status in ('OPEN', 'IN_REVIEW')
                           and p.period_start <= :to and p.period_end >= :f
                           and not exists (select 1 from att.timesheet_correction x where x.tenant_id = c.tenant_id
                                              and x.id = any(c.correction_ids) and x.status = 'PENDING')""")
                .param("t", tenant()).param("e", employmentId).param("f", from).param("to", to)
                .query((rs, n) -> new ConfirmedAnswer(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class),
                        rs.getObject(5, LocalDate.class)))
                .list();
    }

    /** D-ta-r2-dev4-03: the employment and work date of a correction request (null when unknown). */
    public Optional<java.util.Map.Entry<UUID, LocalDate>> correctionDay(UUID correctionId) {
        return db.jdbc().sql("""
                        select employment_id, work_date from att.timesheet_correction
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", correctionId)
                .query((rs, n) -> java.util.Map.entry(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class)))
                .optional();
    }

    /** D-ta-r2-dev4-03: DISPUTED -> RECONFIRM_REQUIRED; false when the answer is no longer DISPUTED. */
    public boolean requireReconfirmationOfDispute(UUID confirmationId) {
        return db.jdbc().sql("""
                        update att.timesheet_confirmation set status = 'RECONFIRM_REQUIRED',
                               reconfirm_required_at = now(), updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id and status = 'DISPUTED'""")
                .param("t", tenant()).param("id", confirmationId).update() > 0;
    }

    /** D-ta-r2-dev4-04: timesheets of the period waiting for a new confirmation (one employment or all). */
    public long reconfirmPending(UUID periodId, UUID employmentId) {
        return db.jdbc().sql("""
                        select count(*) from att.timesheet_confirmation
                         where tenant_id = :t and period_id = :p and status = 'RECONFIRM_REQUIRED'
                           and (cast(:e as uuid) is null or employment_id = :e)""")
                .param("t", tenant()).param("p", periodId).param("e", employmentId).query(Long.class).single();
    }

    /** D-ta-r2-dev4-05: an answer or a sign-off of an OPEN / IN_REVIEW period still without its baseline. */
    public record MissingBaseline(UUID id, UUID periodId, UUID legalEntityId, UUID subjectId, LocalDate periodStart,
            LocalDate periodEnd) {
    }

    /** Answers (any status) of OPEN / IN_REVIEW periods with no summary; {@code subjectId} = the employment. */
    public List<MissingBaseline> confirmationsWithoutSummary() {
        return db.jdbc().sql("""
                        select c.id, c.period_id, c.legal_entity_id, c.employment_id, p.period_start, p.period_end
                          from att.timesheet_confirmation c
                          join att.attendance_period p on p.tenant_id = c.tenant_id and p.id = c.period_id
                         where c.tenant_id = :t and c.summary is null and p.status in ('OPEN', 'IN_REVIEW')
                         order by c.id""")
                .param("t", tenant()).query(SignoffStore::missingBaseline).list();
    }

    /** SIGNED sign-offs of OPEN / IN_REVIEW periods with no fingerprint; {@code subjectId} = the org unit. */
    public List<MissingBaseline> signoffsWithoutHash() {
        return db.jdbc().sql("""
                        select s.id, s.period_id, s.legal_entity_id, s.org_unit_id, p.period_start, p.period_end
                          from att.timesheet_signoff s
                          join att.attendance_period p on p.tenant_id = s.tenant_id and p.id = s.period_id
                         where s.tenant_id = :t and s.status = 'SIGNED' and s.summary_hash is null
                           and p.status in ('OPEN', 'IN_REVIEW')
                         order by s.id""")
                .param("t", tenant()).query(SignoffStore::missingBaseline).list();
    }

    /** Stores the baseline summary of an answer that has none (never overwrites one). */
    public boolean backfillConfirmationSummary(UUID confirmationId, String summary) {
        return db.jdbc().sql("""
                        update att.timesheet_confirmation set summary = cast(:s as jsonb)
                         where tenant_id = :t and id = :id and summary is null""")
                .param("t", tenant()).param("id", confirmationId).param("s", summary).update() > 0;
    }

    /** Stores the baseline fingerprint of a SIGNED sign-off that has none (never overwrites one). */
    public boolean backfillSignoffHash(UUID signoffId, String hash) {
        return db.jdbc().sql("""
                        update att.timesheet_signoff set summary_hash = :h
                         where tenant_id = :t and id = :id and status = 'SIGNED' and summary_hash is null""")
                .param("t", tenant()).param("id", signoffId).param("h", hash).update() > 0;
    }

    private static MissingBaseline missingBaseline(ResultSet rs, int n) throws SQLException {
        return new MissingBaseline(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, LocalDate.class),
                rs.getObject(6, LocalDate.class));
    }
    // end Dev4 ta-p2-r3

    private static Signoff signoff(ResultSet rs, int n) throws SQLException {
        return new Signoff(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getInt(7), rs.getInt(8),
                rs.getInt(9), rs.getInt(10), instant(rs.getTimestamp(11)), rs.getObject(12, UUID.class),
                instant(rs.getTimestamp(13)), rs.getString(14), rs.getBoolean(15));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
