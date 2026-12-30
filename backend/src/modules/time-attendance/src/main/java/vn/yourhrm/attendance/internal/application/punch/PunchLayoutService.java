package vn.yourhrm.attendance.internal.application.punch;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts.Converted;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts.Layout;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts.RowError;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts.StandardRow;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.punch.PunchLayoutStore;
import vn.yourhrm.attendance.internal.infra.punch.PunchLayoutStore.LayoutRow;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * P2C Dev3 (US-ATT-017, BR-ATT-021 (b) / 025; Q9 moved to P2): tenant-defined layouts of punch export files. A layout
 * is tenant configuration ({@code att.device.update} with a tenant-wide scope to change, {@code att.punch.import} or
 * {@code att.device.view} to read). {@link #convert} turns a file of that layout into the standard template
 * {@code ATT_PUNCH_EXCEL}; the converted file is then imported through Core's engine like any standard file (dry run,
 * row errors, quarantine, partial commit, void), so the layout adds no second write path for punches. Rows the layout
 * cannot read are listed in the preview and left out of the converted file.
 */
@Service
public class PunchLayoutService {

    static final int PREVIEW_ROWS = 20;

    public record LayoutInput(String code, String nameVi, String nameEn, Integer headerRow,
            Map<String, String> columns, String datePattern, String timePattern, String dateTimePattern,
            List<String> directionIn, List<String> directionOut, String defaultTerminal, String status) {
    }

    public record LayoutView(UUID id, String code, String nameVi, String nameEn, int headerRow,
            Map<String, String> columns, String datePattern, String timePattern, String dateTimePattern,
            List<String> directionIn, List<String> directionOut, String defaultTerminal, String status, int version,
            Instant updatedAt, UUID updatedBy) {
    }

    public record Preview(UUID layoutId, int convertedRows, List<StandardRow> sample, List<RowError> errors,
            List<String> unmappedHeaders, String targetImportType) {
    }

    /** A converted file: the standard workbook and its preview. */
    public record Conversion(byte[] workbook, String fileName, Preview preview) {
    }

    private final PunchLayoutStore store;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;

    public PunchLayoutService(PunchLayoutStore store, AuthorizationService authz, AuditLog audit,
            BusinessClock clock) {
        this.store = store;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
    }

    @AttTransactional(readOnly = true)
    public List<LayoutView> list() {
        return store.list().stream().map(PunchLayoutService::view).toList();
    }

    @AttTransactional(readOnly = true)
    public LayoutView get(UUID id) {
        return view(load(id));
    }

    @AttTransactional
    public LayoutView create(LayoutInput in) {
        requireTenantWide();
        String code = in.code() == null ? "" : in.code().strip().toUpperCase(Locale.ROOT);
        Layout l = layout(code, in);
        if (store.codeTaken(code)) {
            throw ApiException.conflict("layout-code-taken", "A layout " + code + " exists already");
        }
        UUID id = Ids.newId();
        store.insert(id, name(in.nameVi()), blankToNull(in.nameEn()), l);
        audit.record(new BusinessAction("CREATE", "att", "punch_import_layout", id, null, Map.of("code", code)));
        return view(load(id));
    }

    @AttTransactional
    public LayoutView update(UUID id, int version, LayoutInput in) {
        requireTenantWide();
        LayoutRow current = load(id);
        Layout l = layout(current.code(), in);
        String status = in.status() == null ? current.status() : in.status().strip().toUpperCase(Locale.ROOT);
        if (!List.of("ACTIVE", "INACTIVE").contains(status)) {
            throw ApiException.unprocessable("invalid-status", "The status is ACTIVE or INACTIVE");
        }
        if (!store.update(id, version, name(in.nameVi()), blankToNull(in.nameEn()), l, status)) {
            throw ApiException.conflict("stale-version", "The layout was changed by someone else; reload it");
        }
        return view(load(id));
    }

    /** Converts without keeping anything: the first rows, the errors and the headers the layout does not use. */
    @AttTransactional(readOnly = true)
    public Preview preview(UUID id, String fileName, byte[] bytes) {
        LayoutRow l = active(id);
        return preview(l, PunchLayouts.convert(l.layout(), PunchFileReader.read(fileName, bytes)));
    }

    @AttTransactional(readOnly = true)
    public Conversion convert(UUID id, String fileName, byte[] bytes) {
        LayoutRow l = active(id);
        Converted c = PunchLayouts.convert(l.layout(), PunchFileReader.read(fileName, bytes));
        if (c.rows().isEmpty()) {
            throw ApiException.unprocessable("nothing-to-convert",
                    "No row of the file could be read with layout " + l.code(),
                    Map.of("errors", c.errors().stream().limit(50).toList()));
        }
        Map<String, String> details = new LinkedHashMap<>();
        details.put("layout", l.code());
        details.put("rows", String.valueOf(c.rows().size()));
        details.put("errors", String.valueOf(c.errors().size()));
        audit.record(new BusinessAction("CONVERT", "att", "punch_import_layout", l.id(), null, details));
        String base = fileName == null || fileName.isBlank() ? "punches" : fileName.replaceAll("\\.[^.]*$", "");
        return new Conversion(PunchFileReader.standardWorkbook(c.rows()),
                base.replaceAll("[^A-Za-z0-9._-]", "_") + "-" + l.code() + ".xlsx", preview(l, c));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static Preview preview(LayoutRow l, Converted c) {
        return new Preview(l.id(), c.rows().size(), c.rows().stream().limit(PREVIEW_ROWS).toList(),
                c.errors().stream().limit(500).toList(), c.unmappedHeaders(), PunchImports.Standard.CODE);
    }

    private LayoutRow load(UUID id) {
        return store.get(id).orElseThrow(() -> ApiException.notFound("Punch layout", id));
    }

    private LayoutRow active(UUID id) {
        LayoutRow l = load(id);
        if (!"ACTIVE".equals(l.status())) {
            throw ApiException.conflict("layout-inactive", "The layout " + l.code() + " is inactive");
        }
        return l;
    }

    /** Layouts are tenant configuration: only a tenant-wide {@code att.device.update} changes them. */
    private void requireTenantWide() {
        if (!authz.scopeFor(AttendancePermissions.DEVICE_UPDATE, clock.today()).tenantWide()) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "tenant-scope-required",
                    "Punch file layouts are tenant configuration: a tenant-wide scope is needed");
        }
    }

    private static Layout layout(String code, LayoutInput in) {
        if (!code.matches("^[A-Z0-9][A-Z0-9_-]{0,39}$")) {
            throw ApiException.unprocessable("invalid-code", "The code is 1-40 of A-Z, 0-9, _ and -");
        }
        Map<String, String> cols = new LinkedHashMap<>();
        if (in.columns() != null) {
            in.columns().forEach((k, v) -> {
                if (v != null && !v.isBlank()) {
                    cols.put(k == null ? "" : k.strip().toLowerCase(Locale.ROOT), v.strip());
                }
            });
        }
        Layout l = new Layout(code, in.headerRow() == null ? 1 : in.headerRow(), cols, blankToNull(in.datePattern()),
                blankToNull(in.timePattern()), blankToNull(in.dateTimePattern()), clean(in.directionIn()),
                clean(in.directionOut()), blankToNull(in.defaultTerminal()));
        List<String> problems = PunchLayouts.validate(l);
        if (!problems.isEmpty()) {
            throw ApiException.unprocessable("invalid-layout",
                    "The layout is not valid: " + String.join("; ", problems), Map.of("problems", problems));
        }
        return l;
    }

    private static List<String> clean(List<String> values) {
        return values == null ? List.of() : values.stream().filter(v -> v != null && !v.isBlank())
                .map(String::strip).distinct().limit(20).toList();
    }

    private static String name(String s) {
        String v = s == null ? "" : s.strip();
        if (v.isEmpty() || v.length() > 200) {
            throw ApiException.unprocessable("invalid-name", "The name is 1-200 characters");
        }
        return v;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static LayoutView view(LayoutRow r) {
        Layout l = r.layout();
        return new LayoutView(r.id(), r.code(), r.nameVi(), r.nameEn(), l.headerRow(), l.columns(), l.datePattern(),
                l.timePattern(), l.dateTimePattern(), l.directionIn(), l.directionOut(), l.defaultTerminal(),
                r.status(), r.version(), r.updatedAt(), r.updatedBy());
    }
}
