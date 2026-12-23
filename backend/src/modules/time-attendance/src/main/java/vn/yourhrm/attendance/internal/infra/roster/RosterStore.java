package vn.yourhrm.attendance.internal.infra.roster;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code att.roster} / {@code att.roster_line} (BR-ATT-017/018). Runs inside the caller's transaction. */
@Component
public class RosterStore {

    public record RosterRow(UUID id, UUID legalEntityId, UUID orgUnitId, UUID locationId, LocalDate periodStart,
            LocalDate periodEnd, String name, String status, UUID copiedFromId, Instant validatedAt,
            Integer findingCount, Integer blockingCount, String overrideReason, String cancelReason,
            Instant publishedAt, UUID publishedBy, int version) {
    }

    public record LineRow(UUID id, UUID rosterId, UUID employmentId, LocalDate workDate, UUID shiftId, String dayKind,
            int lineVersion, String note) {
    }

    /** A line to write: {@code shiftId} only for WORK. */
    public record LineData(UUID employmentId, LocalDate workDate, String dayKind, UUID shiftId, String note) {
    }

    /** Where an employment works in the org unit: one assignment line version (projection of People). */
    public record Member(UUID employmentId, UUID legalEntityId, UUID orgUnitId, UUID locationId, UUID jobTitleId,
            LocalDate validFrom, LocalDate validTo) {
    }

    private static final String ROSTER_COLUMNS = """
            select id, legal_entity_id, org_unit_id, location_id, period_start, period_end, name, status,
                   copied_from_id, validated_at, finding_count, blocking_count, override_reason, cancel_reason,
                   published_at, published_by, version
              from att.roster
            """;

    private static final String LINE_COLUMNS = """
            select id, roster_id, employment_id, work_date, shift_id, day_kind, line_version, note
              from att.roster_line
            """;

    private final AttDb db;

    public RosterStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    public UUID insert(UUID legalEntityId, UUID orgUnitId, UUID locationId, LocalDate start, LocalDate end, String name,
            UUID copiedFrom) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into att.roster (tenant_id, id, legal_entity_id, org_unit_id, location_id, period_start,
                               period_end, name, copied_from_id, created_by, updated_by)
                        values (:t, :id, :le, :ou, :loc, :s, :e, :n, :cp, :by, :by)""")
                .param("t", tenant()).param("id", id).param("le", legalEntityId).param("ou", orgUnitId)
                .param("loc", locationId).param("s", start).param("e", end).param("n", name).param("cp", copiedFrom)
                .param("by", user()).update();
        return id;
    }

    public Optional<RosterRow> find(UUID id) {
        return db.jdbc().sql(ROSTER_COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant())
                .param("id", id).query(RosterStore::roster).optional();
    }

    /** Locks the roster row (concurrent line edits / publication). */
    public Optional<RosterRow> lock(UUID id) {
        return db.jdbc().sql(ROSTER_COLUMNS + " where tenant_id = :t and id = :id for update").param("t", tenant())
                .param("id", id).query(RosterStore::roster).optional();
    }

    /** Rosters overlapping {@code [from, to]}, optionally of one legal entity / org unit / status. */
    public List<RosterRow> list(UUID legalEntityId, UUID orgUnitId, String status, LocalDate from, LocalDate to) {
        return db.jdbc().sql(ROSTER_COLUMNS + """
                         where tenant_id = :t and period_start <= :to and period_end >= :f
                           and (cast(:le as uuid) is null or legal_entity_id = :le)
                           and (cast(:ou as uuid) is null or org_unit_id = :ou)
                           and (cast(:st as text) is null or status = :st)
                         order by period_start, id""")
                .param("t", tenant()).param("f", from).param("to", to).param("le", legalEntityId)
                .param("ou", orgUnitId).param("st", status).query(RosterStore::roster).list();
    }

    /** Bumps the roster's version; false when {@code version} is stale. */
    public boolean touch(UUID id, int version) {
        return db.jdbc().sql("""
                        update att.roster set version = version + 1, updated_by = :by, validated_at = null,
                               finding_count = null, blocking_count = null
                         where tenant_id = :t and id = :id and version = :v""")
                .param("by", user()).param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    public void rename(UUID id, String name) {
        db.jdbc().sql("update att.roster set name = :n where tenant_id = :t and id = :id").param("n", name)
                .param("t", tenant()).param("id", id).update();
    }

    public void setValidation(UUID id, int findings, int blocking) {
        db.jdbc().sql("""
                        update att.roster set validated_at = now(), finding_count = :f, blocking_count = :b
                         where tenant_id = :t and id = :id""")
                .param("f", findings).param("b", blocking).param("t", tenant()).param("id", id).update();
    }

    public void publish(UUID id, String overrideReason) {
        db.jdbc().sql("""
                        update att.roster set status = 'PUBLISHED', published_at = now(), published_by = :by,
                               override_reason = :r, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'DRAFT'""")
                .param("by", user()).param("r", overrideReason).param("t", tenant()).param("id", id).update();
    }

    /** Keeps the latest override reason of a published roster whose lines were changed despite findings. */
    public void setOverrideReason(UUID id, String reason) {
        db.jdbc().sql("update att.roster set override_reason = :r where tenant_id = :t and id = :id")
                .param("r", reason).param("t", tenant()).param("id", id).update();
    }

    public void cancel(UUID id, String reason) {
        db.jdbc().sql("""
                        update att.roster set status = 'CANCELLED', cancel_reason = :r, updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and id = :id and status <> 'CANCELLED'""")
                .param("r", reason).param("by", user()).param("t", tenant()).param("id", id).update();
    }

    // ------------------------------------------------------------------------------------------------ lines

    public List<LineRow> lines(UUID rosterId) {
        return db.jdbc().sql(LINE_COLUMNS + " where tenant_id = :t and roster_id = :r order by employment_id, work_date")
                .param("t", tenant()).param("r", rosterId).query(RosterStore::line).list();
    }

    public Optional<LineRow> line(UUID lineId) {
        return db.jdbc().sql(LINE_COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant())
                .param("id", lineId).query(RosterStore::line).optional();
    }

    public Optional<LineRow> line(UUID rosterId, UUID employmentId, LocalDate date) {
        return db.jdbc().sql(LINE_COLUMNS + " where tenant_id = :t and roster_id = :r and employment_id = :e"
                        + " and work_date = :d")
                .param("t", tenant()).param("r", rosterId).param("e", employmentId).param("d", date)
                .query(RosterStore::line).optional();
    }

    /**
     * Inserts or changes the line of the employment and date; a changed line of a published roster gets
     * {@code line_version + 1}. @return true when something changed
     */
    public boolean upsert(UUID rosterId, LineData d, boolean published) {
        Optional<LineRow> cur = line(rosterId, d.employmentId(), d.workDate());
        if (cur.isEmpty()) {
            db.jdbc().sql("""
                            insert into att.roster_line (tenant_id, id, roster_id, employment_id, work_date, shift_id,
                                   day_kind, note, created_by, updated_by)
                            values (:t, :id, :r, :e, :d, :s, :k, :n, :by, :by)""")
                    .param("t", tenant()).param("id", Ids.newId()).param("r", rosterId).param("e", d.employmentId())
                    .param("d", d.workDate()).param("s", d.shiftId()).param("k", d.dayKind()).param("n", d.note())
                    .param("by", user()).update();
            return true;
        }
        LineRow c = cur.get();
        if (java.util.Objects.equals(c.shiftId(), d.shiftId()) && c.dayKind().equals(d.dayKind())
                && java.util.Objects.equals(c.note(), d.note())) {
            return false;
        }
        db.jdbc().sql("""
                        update att.roster_line set shift_id = :s, day_kind = :k, note = :n, updated_by = :by,
                               line_version = line_version + :bump, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", d.shiftId()).param("k", d.dayKind()).param("n", d.note()).param("by", user())
                .param("bump", published ? 1 : 0).param("t", tenant()).param("id", c.id()).update();
        return true;
    }

    /** Sets the day kind and shift of one line (shift swap), bumping {@code line_version}. */
    public void setShift(UUID lineId, String dayKind, UUID shiftId) {
        db.jdbc().sql("""
                        update att.roster_line set shift_id = :s, day_kind = :k, updated_by = :by,
                               line_version = line_version + 1, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", shiftId).param("k", dayKind).param("by", user()).param("t", tenant()).param("id", lineId)
                .update();
    }

    public boolean delete(UUID rosterId, UUID employmentId, LocalDate date) {
        return db.jdbc().sql("delete from att.roster_line where tenant_id = :t and roster_id = :r and employment_id = :e"
                        + " and work_date = :d")
                .param("t", tenant()).param("r", rosterId).param("e", employmentId).param("d", date).update() == 1;
    }

    /** Lines of other PUBLISHED rosters for the same employment and date as a line of {@code rosterId}. */
    public List<LineRow> publishedClashes(UUID rosterId) {
        return db.jdbc().sql("""
                        select o.id, o.roster_id, o.employment_id, o.work_date, o.shift_id, o.day_kind, o.line_version,
                               o.note
                          from att.roster_line l
                          join att.roster_line o on o.tenant_id = l.tenant_id and o.employment_id = l.employment_id
                                                and o.work_date = l.work_date and o.roster_id <> l.roster_id
                          join att.roster r on r.tenant_id = o.tenant_id and r.id = o.roster_id
                         where l.tenant_id = :t and l.roster_id = :r and r.status = 'PUBLISHED'
                         order by o.employment_id, o.work_date""")
                .param("t", tenant()).param("r", rosterId).query(RosterStore::line).list();
    }

    /** Published lines of the employments on {@code [from, to]} (shift swap partners, ESS). */
    public List<LineRow> publishedLines(Collection<UUID> employmentIds, LocalDate from, LocalDate to) {
        if (employmentIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql("""
                        select l.id, l.roster_id, l.employment_id, l.work_date, l.shift_id, l.day_kind, l.line_version,
                               l.note
                          from att.roster_line l
                          join att.roster r on r.tenant_id = l.tenant_id and r.id = l.roster_id
                         where l.tenant_id = :t and r.status = 'PUBLISHED' and l.employment_id in (:e)
                           and l.work_date between :f and :to
                         order by l.work_date, l.employment_id""")
                .param("t", tenant()).param("e", employmentIds).param("f", from).param("to", to)
                .query(RosterStore::line).list();
    }

    /** Published lines of a roster on one date (colleagues to swap with). */
    public List<LineRow> linesOn(UUID rosterId, LocalDate date) {
        return db.jdbc().sql(LINE_COLUMNS + " where tenant_id = :t and roster_id = :r and work_date = :d"
                        + " order by employment_id")
                .param("t", tenant()).param("r", rosterId).param("d", date).query(RosterStore::line).list();
    }

    // ------------------------------------------------------------------------------------------------ members

    /** Assignment line versions in the org unit (and location, when given) overlapping {@code [from, to]}. */
    public List<Member> members(UUID orgUnitId, UUID locationId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select employment_id, legal_entity_id, org_unit_id, location_id, job_title_id, valid_from,
                               valid_to
                          from att.ext_hr_assignment
                         where tenant_id = :t and org_unit_id = :ou
                           and (cast(:loc as uuid) is null or location_id = :loc)
                           and valid_from <= :to and (valid_to is null or valid_to > :f)
                         order by employment_id, valid_from""")
                .param("t", tenant()).param("ou", orgUnitId).param("loc", locationId).param("f", from)
                .param("to", to).query(RosterStore::member).list();
    }

    /** The assignment line versions of an employment covering {@code date}. */
    public List<Member> assignmentsOn(UUID employmentId, LocalDate date) {
        return db.jdbc().sql("""
                        select employment_id, legal_entity_id, org_unit_id, location_id, job_title_id, valid_from,
                               valid_to
                          from att.ext_hr_assignment
                         where tenant_id = :t and employment_id = :e
                           and valid_from <= :d and (valid_to is null or valid_to > :d)
                         order by valid_from desc""")
                .param("t", tenant()).param("e", employmentId).param("d", date).query(RosterStore::member).list();
    }

    // ------------------------------------------------------------------------------------------------ mapping

    private static RosterRow roster(ResultSet rs, int n) throws SQLException {
        return new RosterRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class),
                rs.getString(7), rs.getString(8), rs.getObject(9, UUID.class), instant(rs.getTimestamp(10)),
                (Integer) rs.getObject(11), (Integer) rs.getObject(12), rs.getString(13), rs.getString(14),
                instant(rs.getTimestamp(15)), rs.getObject(16, UUID.class), rs.getInt(17));
    }

    private static LineRow line(ResultSet rs, int n) throws SQLException {
        return new LineRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, LocalDate.class), rs.getObject(5, UUID.class), rs.getString(6), rs.getInt(7),
                rs.getString(8));
    }

    private static Member member(ResultSet rs, int n) throws SQLException {
        return new Member(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getObject(6, LocalDate.class),
                rs.getObject(7, LocalDate.class));
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
