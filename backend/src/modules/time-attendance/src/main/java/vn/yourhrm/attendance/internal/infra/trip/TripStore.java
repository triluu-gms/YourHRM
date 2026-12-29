package vn.yourhrm.attendance.internal.infra.trip;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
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

/**
 * Business trips ({@code att.business_trip}) and work-from-home requests ({@code att.remote_work_request}) of
 * BR-ATT-070: one row shape for both, told apart by {@code kind} TRIP / WFH.
 */
@Component
public class TripStore {

    public static final String TRIP = "TRIP";
    public static final String WFH = "WFH";

    /** A trip or WFH request; trip-only fields are null for WFH. */
    public record TripRow(String kind, UUID id, UUID employmentId, UUID personId, UUID legalEntityId, UUID orgUnitId,
            LocalDate startDate, LocalDate endDate, String startPart, String endPart, BigDecimal durationDays,
            String destination, boolean overseas, String countryCode, String purpose, UUID costCentreId,
            String projectCode, String reason, String status, UUID workflowInstanceId, Instant decidedAt,
            UUID decidedBy, Instant cancelledAt, String cancelReason, Instant createdAt) {

        /** The attendance code of an approved day: CTNN overseas, CT domestic, WFH. */
        public String attendanceCode() {
            return WFH.equals(kind) ? "WFH" : overseas ? "CTNN" : "CT";
        }
    }

    public record NewTrip(String kind, UUID employmentId, UUID personId, UUID legalEntityId, UUID orgUnitId,
            LocalDate startDate, LocalDate endDate, String startPart, String endPart, BigDecimal durationDays,
            String destination, boolean overseas, String countryCode, String purpose, UUID costCentreId,
            String projectCode, String reason) {
    }

    private final AttDb db;

    public TripStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    private static String table(String kind) {
        return WFH.equals(kind) ? "att.remote_work_request" : "att.business_trip";
    }

    private static final String SELECT = """
            select 'TRIP' as kind, id, employment_id, person_id, legal_entity_id, org_unit_id, start_date, end_date,
                   start_part, end_part, duration_days, destination, is_overseas, country_code, purpose,
                   cost_centre_id, project_code, null::text as reason, status, workflow_instance_id, decided_at,
                   decided_by, cancelled_at, cancel_reason, created_at
              from att.business_trip where tenant_id = :t %1$s
            union all
            select 'WFH', id, employment_id, person_id, legal_entity_id, org_unit_id, start_date, end_date,
                   start_part, end_part, duration_days, null, false, null, null, null, null, reason, status,
                   workflow_instance_id, decided_at, decided_by, cancelled_at, cancel_reason, created_at
              from att.remote_work_request where tenant_id = :t %1$s
            """;

    public UUID insert(NewTrip n) {
        UUID id = Ids.newId();
        if (WFH.equals(n.kind())) {
            db.jdbc().sql("""
                            insert into att.remote_work_request (tenant_id, id, employment_id, person_id,
                                   legal_entity_id, org_unit_id, start_date, end_date, start_part, end_part,
                                   duration_days, reason, status, created_by, updated_by)
                            values (:t, :id, :e, :p, :le, :ou, :s, :en, :sp, :ep, :d, :r, 'PENDING', :by, :by)""")
                    .param("t", tenant()).param("id", id).param("e", n.employmentId()).param("p", n.personId())
                    .param("le", n.legalEntityId()).param("ou", n.orgUnitId()).param("s", n.startDate())
                    .param("en", n.endDate()).param("sp", n.startPart()).param("ep", n.endPart())
                    .param("d", n.durationDays()).param("r", n.reason()).param("by", actor()).update();
        } else {
            db.jdbc().sql("""
                            insert into att.business_trip (tenant_id, id, employment_id, person_id, legal_entity_id,
                                   org_unit_id, start_date, end_date, start_part, end_part, duration_days,
                                   destination, is_overseas, country_code, purpose, cost_centre_id, project_code,
                                   status, created_by, updated_by)
                            values (:t, :id, :e, :p, :le, :ou, :s, :en, :sp, :ep, :d, :dest, :os, :cc, :pur, :cost,
                                   :proj, 'PENDING', :by, :by)""")
                    .param("t", tenant()).param("id", id).param("e", n.employmentId()).param("p", n.personId())
                    .param("le", n.legalEntityId()).param("ou", n.orgUnitId()).param("s", n.startDate())
                    .param("en", n.endDate()).param("sp", n.startPart()).param("ep", n.endPart())
                    .param("d", n.durationDays()).param("dest", n.destination()).param("os", n.overseas())
                    .param("cc", n.countryCode()).param("pur", n.purpose()).param("cost", n.costCentreId())
                    .param("proj", n.projectCode()).param("by", actor()).update();
        }
        return id;
    }

    public Optional<TripRow> find(UUID id) {
        return db.jdbc().sql(SELECT.formatted("and id = :id")).param("t", tenant()).param("id", id)
                .query(TripStore::map).optional();
    }

    /** Locks the row of the request (either table). */
    public Optional<TripRow> findForUpdate(UUID id) {
        for (String kind : List.of(TRIP, WFH)) {
            Optional<UUID> locked = db.jdbc().sql("select id from " + table(kind)
                            + " where tenant_id = :t and id = :id for update")
                    .param("t", tenant()).param("id", id).query(UUID.class).optional();
            if (locked.isPresent()) {
                return find(id);
            }
        }
        return Optional.empty();
    }

    public void setWorkflow(String kind, UUID id, UUID instanceId) {
        db.jdbc().sql("update " + table(kind) + " set workflow_instance_id = :w where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).param("w", instanceId).update();
    }

    /** Moves the request from {@code from} to {@code to}; false when it was no longer in {@code from}. */
    public boolean setStatus(String kind, UUID id, String from, String to, UUID decidedBy, String cancelReason) {
        return db.jdbc().sql("update " + table(kind) + """
                         set status = :to,
                             decided_at = case when :to in ('APPROVED','REJECTED') then now() else decided_at end,
                             decided_by = case when :to in ('APPROVED','REJECTED') then cast(:dec as uuid)
                                               else decided_by end,
                             cancelled_at = case when :to = 'CANCELLED' then now() else cancelled_at end,
                             cancelled_by = case when :to = 'CANCELLED' then cast(:by as uuid) else cancelled_by end,
                             cancel_reason = coalesce(:cr, cancel_reason),
                             updated_at = now(), updated_by = :by, version = version + 1
                       where tenant_id = :t and id = :id and status = :from""")
                .param("t", tenant()).param("id", id).param("from", from).param("to", to).param("dec", decidedBy)
                .param("cr", cancelReason).param("by", actor()).update() == 1;
    }

    /** PENDING / APPROVED trips and WFH requests of the employment overlapping {@code [from, to]}. */
    public List<TripRow> openOf(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("select * from (" + SELECT.formatted(
                        "and employment_id = :e and start_date <= :to and end_date >= :f "
                                + "and status in ('PENDING','APPROVED')") + ") x order by start_date, id")
                .param("t", tenant()).param("e", employmentId).param("f", from).param("to", to)
                .query(TripStore::map).list();
    }

    /** Every request of the employment overlapping {@code [from, to]}, any status. */
    public List<TripRow> ofEmployment(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("select * from (" + SELECT.formatted(
                        "and employment_id = :e and start_date <= :to and end_date >= :f") + ") x "
                        + "order by start_date desc, id")
                .param("t", tenant()).param("e", employmentId).param("f", from).param("to", to)
                .query(TripStore::map).list();
    }

    /** Requests overlapping {@code [from, to]} in the caller's scope (legal entity / org unit of the request). */
    public List<TripRow> list(String kind, String status, UUID legalEntityId, UUID orgUnitId, LocalDate from,
            LocalDate to, ScopePredicate scope, int limit, int offset) {
        SqlFragment f = scope.toSql(new Columns("x.legal_entity_id", "x.org_unit_id", null, "x.employment_id"),
                "sc");
        return db.jdbc().sql("select * from (" + SELECT.formatted("and start_date <= :to and end_date >= :f")
                        + ") x where (cast(:k as text) is null or x.kind = :k)"
                        + " and (cast(:st as text) is null or x.status = :st)"
                        + " and (cast(:le as uuid) is null or x.legal_entity_id = :le)"
                        + " and (cast(:ou as uuid) is null or x.org_unit_id = :ou) and " + f.sql()
                        + " order by x.start_date desc, x.id limit :lim offset :off")
                .param("t", tenant()).param("f", from).param("to", to).param("k", kind).param("st", status)
                .param("le", legalEntityId).param("ou", orgUnitId).params(f.params()).param("lim", limit)
                .param("off", offset).query(TripStore::map).list();
    }

    private static final String SLOTS = """
            int4range((cast(:s as date) - date '2000-01-01') * 2 + case cast(:sp as text) when 'PM' then 1 else 0 end,
                      (cast(:en as date) - date '2000-01-01') * 2 + case cast(:ep as text) when 'AM' then 1 else 2 end)""";

    private static String slots(String alias) {
        return ("int4range((%1$s.start_date - date '2000-01-01') * 2 + case %1$s.start_part when 'PM' then 1 else 0 end,"
                + " (%1$s.end_date - date '2000-01-01') * 2 + case %1$s.end_part when 'AM' then 1 else 2 end)")
                .formatted(alias);
    }

    /**
     * Whether a PENDING / APPROVED trip or WFH request of the employment (other than {@code exceptId}) shares a half
     * day with {@code [start startPart, end endPart]}.
     */
    public boolean tripOverlaps(UUID employmentId, LocalDate start, LocalDate end, String startPart, String endPart,
            UUID exceptId) {
        return Boolean.TRUE.equals(db.jdbc().sql("""
                        select exists (select 1 from att.business_trip b where b.tenant_id = :t and b.employment_id = :e
                                  and b.status in ('PENDING','APPROVED') and b.id is distinct from :x
                                  and %1$s && %2$s)
                            or exists (select 1 from att.remote_work_request b where b.tenant_id = :t
                                  and b.employment_id = :e and b.status in ('PENDING','APPROVED')
                                  and b.id is distinct from :x and %1$s && %2$s)""".formatted(slots("b"), SLOTS))
                .param("t", tenant()).param("e", employmentId).param("x", exceptId).param("s", start)
                .param("en", end).param("sp", startPart).param("ep", endPart).query(Boolean.class).single());
    }

    /** Whether a PENDING / APPROVED leave (day, half day or hourly) of the employment lies in the half days given. */
    public boolean leaveOverlaps(UUID employmentId, LocalDate start, LocalDate end, String startPart,
            String endPart) {
        return Boolean.TRUE.equals(db.jdbc().sql("""
                        select exists (select 1 from att.leave_request r where r.tenant_id = :t
                                  and r.employment_id = :e and r.status in ('PENDING','APPROVED')
                                  and (case when r.request_unit = 'HOUR'
                                            then r.start_date between cast(:s as date) and cast(:en as date)
                                            else r.slot_range && %s end))""".formatted(SLOTS))
                .param("t", tenant()).param("e", employmentId).param("s", start).param("en", end)
                .param("sp", startPart).param("ep", endPart).query(Boolean.class).single());
    }

    /** Approved trip / WFH half days of the employment in {@code [from, to]} for daily processing. */
    public List<TripRow> approvedOf(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("select * from (" + SELECT.formatted(
                        "and employment_id = :e and start_date <= :to and end_date >= :f and status = 'APPROVED'")
                        + ") x order by start_date, id")
                .param("t", tenant()).param("e", employmentId).param("f", from).param("to", to)
                .query(TripStore::map).list();
    }

    /** Workflow instance → request (for the outcome listener); empty when unknown. */
    public Optional<TripRow> byWorkflow(UUID instanceId) {
        return db.jdbc().sql(SELECT.formatted("and workflow_instance_id = :w")).param("t", tenant())
                .param("w", instanceId).query(TripStore::map).optional();
    }

    private static TripRow map(ResultSet rs, int n) throws SQLException {
        return new TripRow(rs.getString("kind"), rs.getObject("id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("org_unit_id", UUID.class),
                rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                rs.getString("start_part"), rs.getString("end_part"), rs.getBigDecimal("duration_days"),
                rs.getString("destination"), rs.getBoolean("is_overseas"), rs.getString("country_code"),
                rs.getString("purpose"), rs.getObject("cost_centre_id", UUID.class), rs.getString("project_code"),
                rs.getString("reason"), rs.getString("status"), rs.getObject("workflow_instance_id", UUID.class),
                instant(rs.getTimestamp("decided_at")), rs.getObject("decided_by", UUID.class),
                instant(rs.getTimestamp("cancelled_at")), rs.getString("cancel_reason"),
                instant(rs.getTimestamp("created_at")));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
