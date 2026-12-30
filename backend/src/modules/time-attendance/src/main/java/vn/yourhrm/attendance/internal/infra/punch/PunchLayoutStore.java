package vn.yourhrm.attendance.internal.infra.punch;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts.Layout;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** P2C Dev3: SQL of {@code att.punch_import_layout} (tenant-defined punch file layouts, US-ATT-017). */
@Component
public class PunchLayoutStore {

    private final AttDb db;
    private final JsonMapper json;

    public PunchLayoutStore(AttDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    public record LayoutRow(UUID id, String code, String nameVi, String nameEn, Layout layout, String status,
            int version, Instant updatedAt, UUID updatedBy) {
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static final String COLUMNS = """
            select id, code, name_vi, name_en, header_row, columns::text as columns, date_pattern, time_pattern,
                   date_time_pattern, to_jsonb(direction_in)::text as dir_in, to_jsonb(direction_out)::text as dir_out,
                   default_terminal, status, version, updated_at, updated_by
              from att.punch_import_layout
            """;

    private LayoutRow row(ResultSet rs, int n) throws SQLException {
        Map<String, String> cols = json.readValue(rs.getString("columns"), new TypeReference<Map<String, String>>() {
        });
        List<String> in = json.readValue(rs.getString("dir_in"), new TypeReference<List<String>>() {
        });
        List<String> out = json.readValue(rs.getString("dir_out"), new TypeReference<List<String>>() {
        });
        OffsetDateTime u = rs.getObject("updated_at", OffsetDateTime.class);
        return new LayoutRow(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name_vi"),
                rs.getString("name_en"), new Layout(rs.getString("code"), rs.getInt("header_row"), cols,
                        rs.getString("date_pattern"), rs.getString("time_pattern"), rs.getString("date_time_pattern"),
                        in, out, rs.getString("default_terminal")),
                rs.getString("status"), rs.getInt("version"), u == null ? null : u.toInstant(),
                rs.getObject("updated_by", UUID.class));
    }

    public List<LayoutRow> list() {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t order by code").param("t", tenant()).query(this::row)
                .list();
    }

    public Optional<LayoutRow> get(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(this::row).optional();
    }

    public boolean codeTaken(String code) {
        return db.jdbc().sql("select count(*) from att.punch_import_layout where tenant_id = :t and code = :c")
                .param("t", tenant()).param("c", code).query(Integer.class).single() > 0;
    }

    public void insert(UUID id, String nameVi, String nameEn, Layout l) {
        db.jdbc().sql("""
                        insert into att.punch_import_layout (tenant_id, id, code, name_vi, name_en, header_row, columns,
                               date_pattern, time_pattern, date_time_pattern, direction_in, direction_out,
                               default_terminal, created_by, updated_by)
                        values (:t, :id, :code, :vi, :en, :hr, cast(:cols as jsonb), :dp, :tp, :dtp,
                               array(select jsonb_array_elements_text(cast(:din as jsonb))),
                               array(select jsonb_array_elements_text(cast(:dout as jsonb))), :term, :by, :by)""")
                .param("t", tenant()).param("id", id).param("code", l.code()).param("vi", nameVi).param("en", nameEn)
                .param("hr", l.headerRow()).param("cols", json.writeValueAsString(l.columns()))
                .param("dp", l.datePattern()).param("tp", l.timePattern()).param("dtp", l.dateTimePattern())
                .param("din", json.writeValueAsString(l.directionIn()))
                .param("dout", json.writeValueAsString(l.directionOut())).param("term", l.defaultTerminal())
                .param("by", TenantContext.current().userAccountId()).update();
    }

    public boolean update(UUID id, int version, String nameVi, String nameEn, Layout l, String status) {
        return db.jdbc().sql("""
                        update att.punch_import_layout set name_vi = :vi, name_en = :en, header_row = :hr,
                               columns = cast(:cols as jsonb), date_pattern = :dp, time_pattern = :tp,
                               date_time_pattern = :dtp,
                               direction_in = array(select jsonb_array_elements_text(cast(:din as jsonb))),
                               direction_out = array(select jsonb_array_elements_text(cast(:dout as jsonb))),
                               default_terminal = :term, status = :st, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("t", tenant()).param("id", id).param("v", version).param("vi", nameVi).param("en", nameEn)
                .param("hr", l.headerRow()).param("cols", json.writeValueAsString(l.columns()))
                .param("dp", l.datePattern()).param("tp", l.timePattern()).param("dtp", l.dateTimePattern())
                .param("din", json.writeValueAsString(l.directionIn()))
                .param("dout", json.writeValueAsString(l.directionOut())).param("term", l.defaultTerminal())
                .param("st", status).param("by", TenantContext.current().userAccountId()).update() == 1;
    }
}
