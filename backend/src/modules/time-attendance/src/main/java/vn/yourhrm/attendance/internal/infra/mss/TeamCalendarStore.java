package vn.yourhrm.attendance.internal.infra.mss;

import java.time.LocalDate;
import java.util.Collection;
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
 * Reads of the team absence calendar (BR-ATT-069) and the manager dashboard (BR-ATT-081): the employments placed in
 * the caller's scope, their open absences (leave, business trip, WFH) and the minimum staffing per org unit
 * ({@code att.team_min_staffing}).
 */
@Component
public class TeamCalendarStore {

    /** Most employments one calendar / dashboard read covers. */
    public static final int MAX_MEMBERS = 2000;

    /** A primary assignment line valid somewhere in the range; {@code validTo} exclusive. */
    public record Member(UUID employmentId, UUID legalEntityId, UUID orgUnitId, UUID locationId, LocalDate validFrom,
            LocalDate validTo) {

        public boolean validOn(LocalDate d) {
            return !d.isBefore(validFrom) && (validTo == null || d.isBefore(validTo));
        }
    }

    /**
     * A PENDING / APPROVED absence: kind LEAVE (type code and category set), TRIP or WFH; unit DAY or HOUR.
     */
    public record Absence(String kind, UUID id, UUID employmentId, String typeCode, String category,
            LocalDate startDate, LocalDate endDate, String startPart, String endPart, String unit, String status) {

        public boolean covers(LocalDate d) {
            return !d.isBefore(startDate) && !d.isAfter(endDate);
        }

        /** Share of the day {@code d} it takes: 1, 0.5 for a half start / end day, 0 for hourly leave. */
        public double share(LocalDate d) {
            if (!covers(d) || "HOUR".equals(unit)) {
                return 0;
            }
            if (d.equals(startDate) && d.equals(endDate)) {
                return "FULL".equals(startPart) && "FULL".equals(endPart) ? 1 : 0.5;
            }
            if (d.equals(startDate) && "PM".equals(startPart)) {
                return 0.5;
            }
            if (d.equals(endDate) && "AM".equals(endPart)) {
                return 0.5;
            }
            return 1;
        }
    }

    public record MinStaffing(UUID id, UUID legalEntityId, UUID orgUnitId, int minAvailable, LocalDate validFrom,
            LocalDate validTo, String note) {

        public boolean validOn(LocalDate d) {
            return !d.isBefore(validFrom) && (validTo == null || d.isBefore(validTo));
        }
    }

    private final AttDb db;

    public TeamCalendarStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /**
     * Primary assignment lines overlapping {@code [from, to]} of employments employed then, in {@code scope}
     * (columns of the line), optionally of one org unit.
     */
    public List<Member> members(LocalDate from, LocalDate to, UUID orgUnitId, ScopePredicate scope) {
        SqlFragment f = scope.toSql(new Columns("x.legal_entity_id", "x.org_unit_id", "x.location_id",
                "x.employment_id"), "sc");
        return db.jdbc().sql("""
                        select x.employment_id, x.legal_entity_id, x.org_unit_id, x.location_id, x.valid_from, x.valid_to
                          from att.ext_hr_assignment x
                          join att.ext_hr_employment e on e.tenant_id = x.tenant_id and e.employment_id = x.employment_id
                         where x.tenant_id = :t and x.assignment_type = 'PRIMARY'
                           and x.valid_during && daterange(cast(:f as date), cast(:to as date), '[]')
                           and e.status <> 'CANCELLED'
                           and e.employment_period && daterange(cast(:f as date), cast(:to as date), '[]')
                           and (cast(:ou as uuid) is null or x.org_unit_id = :ou) and """ + " " + f.sql() + " " + """
                         order by x.org_unit_id, x.employment_id, x.valid_from limit :lim""")
                .param("t", tenant()).param("f", from).param("to", to).param("ou", orgUnitId).params(f.params())
                .param("lim", MAX_MEMBERS).query((rs, n) -> new Member(rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class),
                        rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class)))
                .list();
    }

    /** PENDING / APPROVED leave, trips and WFH of the employments overlapping {@code [from, to]}. */
    public List<Absence> absences(Collection<UUID> employmentIds, LocalDate from, LocalDate to) {
        if (employmentIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql("""
                        select 'LEAVE', r.id, r.employment_id, t.code, t.leave_category, r.start_date, r.end_date,
                               r.start_part, r.end_part, r.request_unit, r.status
                          from att.leave_request r
                          join att.leave_type t on t.tenant_id = r.tenant_id and t.id = r.leave_type_id
                         where r.tenant_id = :t and r.employment_id in (:e) and r.status in ('PENDING','APPROVED')
                           and r.start_date <= :to and r.end_date >= :f
                        union all
                        select 'TRIP', b.id, b.employment_id, null, null, b.start_date, b.end_date, b.start_part,
                               b.end_part, 'DAY', b.status
                          from att.business_trip b
                         where b.tenant_id = :t and b.employment_id in (:e) and b.status in ('PENDING','APPROVED')
                           and b.start_date <= :to and b.end_date >= :f
                        union all
                        select 'WFH', w.id, w.employment_id, null, null, w.start_date, w.end_date, w.start_part,
                               w.end_part, 'DAY', w.status
                          from att.remote_work_request w
                         where w.tenant_id = :t and w.employment_id in (:e) and w.status in ('PENDING','APPROVED')
                           and w.start_date <= :to and w.end_date >= :f
                         order by 6, 3""")
                .param("t", tenant()).param("e", List.copyOf(employmentIds)).param("f", from).param("to", to)
                .query((rs, n) -> new Absence(rs.getString(1), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5),
                        rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class), rs.getString(8),
                        rs.getString(9), rs.getString(10), rs.getString(11)))
                .list();
    }

    // ------------------------------------------------------------------------------------- minimum staffing

    private static final String MIN_COLUMNS = """
            select id, legal_entity_id, org_unit_id, min_available, valid_from, valid_to, note
              from att.team_min_staffing""";

    public List<MinStaffing> minStaffing(Collection<UUID> orgUnitIds, LocalDate from, LocalDate to) {
        if (orgUnitIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql(MIN_COLUMNS + " " + """
                         where tenant_id = :t and org_unit_id in (:ou)
                           and valid_during && daterange(cast(:f as date), cast(:to as date), '[]')
                         order by org_unit_id, valid_from""")
                .param("t", tenant()).param("ou", List.copyOf(orgUnitIds)).param("f", from).param("to", to)
                .query(TeamCalendarStore::min).list();
    }

    public List<MinStaffing> minStaffingIn(ScopePredicate scope, UUID orgUnitId) {
        SqlFragment f = scope.toSql(new Columns("legal_entity_id", "org_unit_id", null, null), "sc");
        return db.jdbc().sql(MIN_COLUMNS + " where tenant_id = :t and (cast(:ou as uuid) is null or org_unit_id = :ou)"
                        + " and " + f.sql() + " order by org_unit_id, valid_from")
                .param("t", tenant()).param("ou", orgUnitId).params(f.params()).query(TeamCalendarStore::min).list();
    }

    public Optional<MinStaffing> findMin(UUID id) {
        return db.jdbc().sql(MIN_COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant())
                .param("id", id).query(TeamCalendarStore::min).optional();
    }

    /** Ends the open row of the org unit the day before {@code validFrom} (a newer setting replaces it). */
    public void endOpenBefore(UUID orgUnitId, LocalDate validFrom) {
        db.jdbc().sql("""
                        update att.team_min_staffing set valid_to = :f, updated_at = now(), updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and org_unit_id = :ou and valid_from < :f
                           and (valid_to is null or valid_to > :f)""")
                .param("t", tenant()).param("ou", orgUnitId).param("f", validFrom)
                .param("by", TenantContext.current().userAccountId()).update();
    }

    public UUID insertMin(UUID legalEntityId, UUID orgUnitId, int min, LocalDate validFrom, LocalDate validTo,
            String note) {
        UUID id = Ids.newId();
        UUID by = TenantContext.current().userAccountId();
        db.jdbc().sql("""
                        insert into att.team_min_staffing (tenant_id, id, legal_entity_id, org_unit_id, min_available,
                               valid_from, valid_to, note, created_by, updated_by)
                        values (:t, :id, :le, :ou, :m, :f, :to, :n, :by, :by)""")
                .param("t", tenant()).param("id", id).param("le", legalEntityId).param("ou", orgUnitId)
                .param("m", min).param("f", validFrom).param("to", validTo).param("n", note).param("by", by).update();
        return id;
    }

    public void deleteMin(UUID id) {
        db.jdbc().sql("delete from att.team_min_staffing where tenant_id = :t and id = :id").param("t", tenant())
                .param("id", id).update();
    }

    private static MinStaffing min(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new MinStaffing(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getInt(4), rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class), rs.getString(7));
    }
}
