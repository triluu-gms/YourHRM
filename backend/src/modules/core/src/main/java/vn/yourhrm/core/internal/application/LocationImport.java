package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.core.internal.application.LocationService.Attributes;
import vn.yourhrm.core.internal.application.LocationService.LocationView;
import vn.yourhrm.core.internal.application.LocationService.VersionView;
import vn.yourhrm.core.internal.domain.LocationType;
import vn.yourhrm.core.internal.domain.TaxCode;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Import of locations / branches at go-live (US-CORE-025, BR-CORE-005/110/114): one row per location code (unique per
 * tenant). A new code creates the location in the row's legal entity from the row's date; an existing code gets a new
 * version from that date (a location never changes its legal entity). The min-wage region is not imported: it follows
 * from the administrative unit through the Legal Parameter Service (BR-CORE-006). Geo-fence and time zone are kept
 * from the current version (set on the screen). Runs through {@link LocationService}, so the importing user's scope
 * applies ({@code core.location.create} on the legal entity, {@code core.location.update} on the location).
 */
@Component
public class LocationImport implements ImportType {

    static final String CODE = "CORE_LOCATION";
    static final String ENTITY = "core.location";

    private final LocationService locations;
    private final AuthorizationService authz;
    private final JdbcClient jdbc;
    private final BusinessClock clock;

    public LocationImport(LocationService locations, AuthorizationService authz, JdbcClient jdbc, BusinessClock clock) {
        this.locations = locations;
        this.authz = authz;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Definition definition() {
        return new Definition(CODE, "core", "Địa điểm / chi nhánh", "Locations / branches", "1",
                CorePermissions.IMPORT_RUN,
                List.of(Column.lookup("legal_entity", "Pháp nhân", "Legal entity", "LEGAL_ENTITY", true),
                        Column.of("code", "Mã địa điểm", "Location code", ColumnType.TEXT, true),
                        Column.of("name", "Tên địa điểm", "Location name", ColumnType.TEXT, true),
                        Column.lookup("location_type", "Loại địa điểm", "Location type", ImportLookups.LOCATION_TYPE,
                                true),
                        new Column("admin_unit_code", "Mã đơn vị hành chính", "Administrative unit code",
                                ColumnType.TEXT, false, null, false,
                                "Mã xã/phường (hoặc tỉnh/TP) theo danh mục đơn vị hành chính hiện hành; dùng để xác"
                                        + " định vùng lương tối thiểu",
                                "Ward (or province) code of the current administrative unit list; determines the"
                                        + " minimum-wage region"),
                        Column.of("address_line", "Địa chỉ", "Address", ColumnType.TEXT, false),
                        Column.of("remote_area", "Vùng sâu, vùng xa", "Remote area", ColumnType.BOOLEAN, false),
                        new Column("dependent_tax_code", "MST đơn vị phụ thuộc", "Dependent unit tax code",
                                ColumnType.TEXT, false, null, false, "MST của pháp nhân kèm hậu tố -NNN",
                                "The legal entity's MST followed by -NNN"),
                        Column.of("valid_from", "Hiệu lực từ", "Valid from", ColumnType.DATE, false)),
                List.of("code"), false, true, List.of(), List.of());
    }

    @Override
    public List<RowMessage> validate(ImportContext ctx, ImportRow row) {
        List<RowMessage> out = new ArrayList<>();
        String code = row.text("code");
        UUID le = row.id("legal_entity");
        LocalDate from = from(ctx, row);
        if (code.length() > 30 || !code.matches("[A-Za-z0-9._-]+")) {
            out.add(RowMessage.error("code", "invalid-code", "Mã chỉ gồm chữ, số, '.', '_', '-' (tối đa 30 ký tự)",
                    "The code may hold letters, digits, '.', '_', '-' (at most 30)"));
        }
        Optional<Existing> existing = existing(code);
        if (existing.isPresent()) {
            Existing e = existing.get();
            if (!e.legalEntityId().equals(le)) {
                out.add(RowMessage.error("legal_entity", "legal-entity-immutable", "Địa điểm " + code
                        + " thuộc pháp nhân khác; một địa điểm không đổi pháp nhân",
                        "Location " + code + " belongs to another legal entity; a location never changes it"));
            } else if (!"ACTIVE".equals(e.status())) {
                out.add(RowMessage.error("code", "location-closed", "Địa điểm " + code + " đã đóng",
                        "Location " + code + " is closed"));
            } else if (!authz.can(CorePermissions.LOCATION_UPDATE, new AuthorizationTarget.Location(e.id()), from)) {
                out.add(RowMessage.error("code", "out-of-scope", "Bạn không có quyền sửa địa điểm " + code,
                        "You may not change location " + code));
            } else if (!jdbc.sql("""
                    select exists (select 1 from core.location_version where tenant_id = sys.current_tenant_id()
                                      and location_id = :id and valid_during @> cast(:d as date))""")
                    .param("id", e.id()).param("d", from).query(Boolean.class).single()) {
                out.add(RowMessage.error("valid_from", "before-first-version", "Địa điểm " + code
                        + " chưa có hiệu lực vào ngày " + from, "Location " + code + " is not in effect on " + from));
            } else {
                out.add(RowMessage.warning("code", "will-update",
                        "Mã đã tồn tại: dòng này tạo phiên bản mới của địa điểm từ ngày hiệu lực",
                        "The code exists: this row adds a version of the location from its date"));
            }
        } else if (!authz.can(CorePermissions.LOCATION_CREATE, new AuthorizationTarget.LegalEntity(le), from)) {
            out.add(RowMessage.error("legal_entity", "out-of-scope", "Bạn không có quyền tạo địa điểm cho pháp nhân này",
                    "You may not create locations in this legal entity"));
        }
        String leTaxCode = jdbc.sql("""
                select tax_code from core.legal_entity_version
                 where tenant_id = sys.current_tenant_id() and legal_entity_id = :le and valid_during @> cast(:d as date)""")
                .param("le", le).param("d", from).query(String.class).optional().orElse(null);
        if (leTaxCode == null) {
            out.add(RowMessage.error("valid_from", "legal-entity-not-in-effect", "Pháp nhân chưa có hiệu lực vào ngày "
                    + from, "The legal entity is not in effect on " + from));
        }
        String adminUnit = row.text("admin_unit_code");
        if (adminUnit != null && !jdbc.sql("""
                select exists (select 1 from core.admin_unit where admin_unit_code = :c
                                  and valid_from <= :d and (valid_to is null or valid_to > :d))""")
                .param("c", adminUnit).param("d", from).query(Boolean.class).single()) {
            out.add(RowMessage.error("admin_unit_code", "unknown-admin-unit", "Không có đơn vị hành chính mã "
                    + adminUnit + " hiệu lực vào ngày " + from, "Administrative unit " + adminUnit
                    + " does not exist on " + from));
        }
        String dtc = row.text("dependent_tax_code");
        if (dtc != null) {
            String parsed = dependentTaxCode(dtc);
            if (parsed == null || (leTaxCode != null && !parsed.startsWith(leTaxCode.substring(0, 10)))) {
                out.add(RowMessage.error("dependent_tax_code", "invalid-dependent-tax-code",
                        "MST đơn vị phụ thuộc phải là MST của pháp nhân kèm hậu tố -NNN",
                        "A dependent tax code is the legal entity's MST followed by -NNN"));
            } else if (jdbc.sql("""
                    select exists (select 1 from core.location_version v join core.location l
                                     on l.tenant_id = v.tenant_id and l.id = v.location_id
                                    where v.tenant_id = sys.current_tenant_id() and v.dependent_tax_code = :dtc
                                      and l.code <> :code)""")
                    .param("dtc", parsed).param("code", code).query(Boolean.class).single()) {
                out.add(RowMessage.error("dependent_tax_code", "dependent-tax-code-taken", "MST " + parsed
                        + " đã được địa điểm khác sử dụng", "Tax code " + parsed + " is used by another location"));
            }
        }
        return out;
    }

    @Override
    public CommitResult commit(ImportContext ctx, ImportRow row) {
        LocalDate from = from(ctx, row);
        String code = row.text("code");
        Optional<Existing> existing = existing(code);
        if (existing.isPresent()) {
            LocationView current = locations.get(existing.get().id(), from);
            VersionView v = current.current();
            locations.changeFrom(current.id(), from, attributes(row, v), current.version());
            return CommitResult.updated(ENTITY, current.id());
        }
        LocationView created = locations.create(code, row.id("legal_entity"), from, attributes(row, null));
        return CommitResult.created(ENTITY, created.id());
    }

    @Override
    public List<String> undoBlockers(ImportContext ctx, List<CommittedRow> rows) {
        List<String> out = new ArrayList<>();
        if (rows.stream().anyMatch(r -> "UPDATED".equals(r.action()))) {
            out.add("The job changed existing locations; their previous versions are not restored automatically");
        }
        UUID[] created = created(rows);
        out.addAll(jdbc.sql("""
                select distinct 'Location ' || l.code || ' is used by org unit ' || u.code
                  from core.org_unit_version v
                  join core.location l on l.tenant_id = v.tenant_id and l.id = v.location_id
                  join core.org_unit u on u.tenant_id = v.tenant_id and u.id = v.org_unit_id
                 where v.tenant_id = :t and v.location_id = any(:ids)""")
                .param("t", ctx.tenantId()).param("ids", created).query(String.class).list());
        out.addAll(jdbc.sql("""
                select distinct 'Location ' || l.code || ' is used by position ' || p.code
                  from core.position_version v
                  join core.location l on l.tenant_id = v.tenant_id and l.id = v.location_id
                  join core.position p on p.tenant_id = v.tenant_id and p.id = v.position_id
                 where v.tenant_id = :t and v.location_id = any(:ids)""")
                .param("t", ctx.tenantId()).param("ids", created).query(String.class).list());
        out.addAll(jdbc.sql("""
                select distinct 'Location ' || l.code || ' has its own settings'
                  from core.setting_value s join core.location l on l.tenant_id = s.tenant_id and l.id = s.location_id
                 where s.tenant_id = :t and s.location_id = any(:ids)""")
                .param("t", ctx.tenantId()).param("ids", created).query(String.class).list());
        out.addAll(jdbc.sql("""
                select distinct 'Role assignment ' || a.id || ' is scoped to an imported location'
                  from core.role_assignment a
                 where a.tenant_id = :t and a.scope_type = 'LOCATION' and a.scope_ids && :ids""")
                .param("t", ctx.tenantId()).param("ids", created).query(String.class).list());
        return out;
    }

    @Override
    public void undo(ImportContext ctx, List<CommittedRow> rows) {
        UUID[] created = created(rows);
        jdbc.sql("delete from core.location_version where tenant_id = :t and location_id = any(:ids)")
                .param("t", ctx.tenantId()).param("ids", created).update();
        jdbc.sql("delete from core.location where tenant_id = :t and id = any(:ids)")
                .param("t", ctx.tenantId()).param("ids", created).update();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private record Existing(UUID id, UUID legalEntityId, String status) {
    }

    /** The row's values over the current version's screen-only fields (time zone, geo-fence). */
    private static Attributes attributes(ImportRow row, VersionView current) {
        Object remote = row.values().get("remote_area");
        String dtc = row.text("dependent_tax_code");
        return new Attributes(row.text("name"), LocationType.valueOf(row.text("location_type")),
                row.text("admin_unit_code"), row.text("address_line"), remote != null && (Boolean) remote,
                current == null ? null : current.timeZone(), current == null ? null : current.latitude(),
                current == null ? null : current.longitude(), current == null ? null : current.geofenceRadiusM(),
                dtc == null ? null : dependentTaxCode(dtc));
    }

    private LocalDate from(ImportContext ctx, ImportRow row) {
        return row.date("valid_from") != null ? row.date("valid_from")
                : ctx.asOfDate() != null ? ctx.asOfDate() : clock.today();
    }

    /** The normalised dependent tax code, or null when it is not NNNNNNNNNN-NNN. */
    private static String dependentTaxCode(String input) {
        try {
            TaxCode t = TaxCode.parse(input);
            return t.isDependentUnit() ? t.value() : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static UUID[] created(List<CommittedRow> rows) {
        return rows.stream().filter(r -> "CREATED".equals(r.action())).map(CommittedRow::targetId)
                .toArray(UUID[]::new);
    }

    private Optional<Existing> existing(String code) {
        return jdbc.sql("""
                select id, legal_entity_id, status from core.location
                 where tenant_id = sys.current_tenant_id() and upper(code) = upper(:c)""")
                .param("c", code)
                .query((rs, n) -> new Existing(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3)))
                .optional();
    }
}
