package vn.yourhrm.attendance.internal.infra.holiday;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.internal.domain.holiday.VnLunarHolidays.Line;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code att.holiday_draft}: lunar-based holidays generated for review (BR-ATT-002). */
@Component
public class HolidayDraftStore {

    public record DraftRow(UUID id, UUID calendarId, int year, String generator, int tzOffsetHours,
            int tetDaysBefore, List<Line> lines, String status, Instant decidedAt, UUID decidedBy, String decisionNote,
            Instant createdAt, UUID createdBy, int version) {
    }

    private static final String COLUMNS = """
            select id, calendar_id, year, generator, tz_offset_hours, tet_days_before, lines::text, status, decided_at,
                   decided_by, decision_note, created_at, created_by, version
              from att.holiday_draft""";

    private final AttDb db;
    private final JsonMapper json;

    public HolidayDraftStore(AttDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    private static Instant instant(ResultSet rs, int i) throws SQLException {
        OffsetDateTime t = rs.getObject(i, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private DraftRow row(ResultSet rs, int n) throws SQLException {
        List<Line> lines = json.readValue(rs.getString(7), new TypeReference<List<Line>>() {
        });
        return new DraftRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3), rs.getString(4),
                rs.getInt(5), rs.getInt(6), lines, rs.getString(8), instant(rs, 9), rs.getObject(10, UUID.class),
                rs.getString(11), instant(rs, 12), rs.getObject(13, UUID.class), rs.getInt(14));
    }

    /** Inserts a DRAFT; 409 {@code holiday-draft-exists} when the calendar already has an open draft of the year. */
    public UUID insert(UUID calendarId, int year, int tzOffsetHours, int tetDaysBefore, List<Line> lines) {
        return insert(calendarId, year, GENERATOR_LUNAR, tzOffsetHours, tetDaysBefore, lines);
    }

    public static final String GENERATOR_LUNAR = "LUNAR_VN";
    /** P2C Dev3: the full VN pack of the year (11 days, solar and lunar), V202702011230. */
    public static final String GENERATOR_PACK = "VN_PACK";

    public UUID insert(UUID calendarId, int year, String generator, int tzOffsetHours, int tetDaysBefore,
            List<Line> lines) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into att.holiday_draft (tenant_id, id, calendar_id, year, generator, tz_offset_hours,
                                   tet_days_before, lines, created_by, updated_by)
                            values (:t, :id, :c, :y, :g, :tz, :before, cast(:lines as jsonb), :by, :by)""")
                    .param("t", tenant()).param("id", id).param("c", calendarId).param("y", year)
                    .param("tz", tzOffsetHours).param("before", tetDaysBefore).param("g", generator)
                    .param("lines", json.writeValueAsString(lines)).param("by", actor()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("holiday-draft-exists", "The calendar already has an open draft for " + year
                    + "; apply or discard it first");
        }
        return id;
    }

    public Optional<DraftRow> draft(UUID calendarId, UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and calendar_id = :c and id = :id")
                .param("t", tenant()).param("c", calendarId).param("id", id).query(this::row).optional();
    }

    public List<DraftRow> drafts(UUID calendarId) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and calendar_id = :c order by year desc, created_at desc")
                .param("t", tenant()).param("c", calendarId).query(this::row).list();
    }

    /** DRAFT → APPLIED / DISCARDED; false when the version is stale or it was decided meanwhile. */
    public boolean decide(UUID id, String status, String note, int version) {
        return db.jdbc().sql("""
                        update att.holiday_draft
                           set status = :st, decided_at = now(), decided_by = :by, decision_note = :note,
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'DRAFT' and version = :v""")
                .param("st", status).param("by", actor()).param("note", note).param("t", tenant()).param("id", id)
                .param("v", version).update() == 1;
    }
}
