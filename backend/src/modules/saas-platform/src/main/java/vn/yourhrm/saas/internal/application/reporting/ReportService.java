package vn.yourhrm.saas.internal.application.reporting;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.api.ExportAuditTrail;
import vn.yourhrm.saas.api.ReportDefinition;
import vn.yourhrm.saas.api.ReportDefinition.Column;
import vn.yourhrm.saas.api.ReportDefinition.Kind;
import vn.yourhrm.saas.api.ReportDefinition.Parameter;
import vn.yourhrm.saas.api.ReportDefinition.Sensitivity;
import vn.yourhrm.saas.api.ReportLimitReached;
import vn.yourhrm.saas.api.ReportProvider;
import vn.yourhrm.saas.internal.domain.reporting.Cells;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.MaskLevel;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.SensitiveDataAccess;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The reporting framework (BR-SAAS-046; US-SAAS-046..049): catalogue by module and role, parameter form, preview, and
 * export to xlsx / PDF / CSV, for reports and list screens alike.
 *
 * <ul>
 * <li><b>Who sees what.</b> A report is visible to a caller holding its permission (any scope) when its entitlement
 * feature is enabled; anything else is a 404, as if it did not exist. The provider reads only the rows of the
 * caller's data scope of that permission (Core's scope predicate, resolved here), so no one can export a row they
 * cannot see on screen (US-SAAS-047).</li>
 * <li><b>Masking.</b> {@code PII} / {@code PAY} columns are replaced by {@value Cells#MASKED} unless the caller's
 * field-mask level of the report permission shows them, in previews and files alike.</li>
 * <li><b>Limits.</b> A synchronous export above {@code yhrm.reporting.max-rows} rows (PDF:
 * {@code yhrm.reporting.max-pdf-rows}) is refused with 422 {@code export-too-large} ({@code background: true}): the
 * caller narrows the parameters or queues it as a background export ({@link ReportExportService}, BR-SAAS-053,
 * limit {@code yhrm.reporting.async-max-rows}).</li>
 * <li><b>Audit.</b> Every export is recorded in Core's audit as a personal-data export: who, report, parameters,
 * format, row count and whether values were unmasked (through {@link ExportAuditTrail}).</li>
 * <li><b>Data as of.</b> Every result carries the time the data was read (OLTP: real time).</li>
 * </ul>
 */
@Service
public class ReportService {

    private static final Logger log = LoggerFactory.getLogger(ReportService.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");
    private static final DateTimeFormatter SHOWN = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    static final int MAX_PREVIEW = 200;

    /** A catalogue entry (no query details). */
    public record ReportSummary(String code, String module, String kind, String nameVi, String nameEn,
            String descriptionVi, String descriptionEn, String category, String dataSource) {
    }

    public record ModuleReports(String module, List<ReportSummary> reports) {
    }

    /** What the parameter form and the column picker need. */
    public record ReportForm(ReportSummary report, List<Parameter> parameters, List<Column> columns,
            boolean canExport) {
    }

    /** First rows of a run, already masked and formatted as shown in the files. */
    public record Preview(String code, LocalDate asOf, Instant dataAsOf, List<Column> columns,
            List<List<String>> rows, boolean truncated, String maskLevel) {
    }

    /**
     * @param parameters parameter or filter values by name (request syntax)
     * @param format     xlsx (default), csv or pdf
     * @param lang       vi (default) or en: headers and titles
     * @param columns    the columns to include, in this order (list screens: the visible ones); empty = all
     */
    public record ExportRequest(Map<String, Object> parameters, String format, String lang, List<String> columns) {
    }

    private record Prepared(ReportCatalogue.Entry entry, ReportProvider.Query query, List<Integer> columnIndexes,
            List<Column> columns) {
    }

    private final ReportCatalogue catalogue;
    private final AuthorizationService authz;
    private final SensitiveDataAccess sensitive;
    private final ObjectProvider<Entitlements> entitlements;
    private final ObjectProvider<ExportAuditTrail> auditTrail;
    private final BusinessClock clock;
    private final int maxRows;
    private final int maxPdfRows;
    private final int asyncMaxRows;

    ReportService(ReportCatalogue catalogue, AuthorizationService authz, SensitiveDataAccess sensitive,
            ObjectProvider<Entitlements> entitlements, ObjectProvider<ExportAuditTrail> auditTrail,
            BusinessClock clock, @Value("${yhrm.reporting.max-rows:50000}") int maxRows,
            @Value("${yhrm.reporting.max-pdf-rows:5000}") int maxPdfRows,
            @Value("${yhrm.reporting.async-max-rows:1000000}") int asyncMaxRows) {
        this.catalogue = catalogue;
        this.authz = authz;
        this.sensitive = sensitive;
        this.entitlements = entitlements;
        this.auditTrail = auditTrail;
        this.clock = clock;
        this.maxRows = maxRows;
        this.maxPdfRows = maxPdfRows;
        this.asyncMaxRows = asyncMaxRows;
    }

    // ============================================================================================ catalogue

    /** The reports (kind REPORT) the caller may run, grouped by module; {@code module} null = all. */
    public List<ModuleReports> catalogue(String module) {
        Map<String, List<ReportSummary>> byModule = new TreeMap<>();
        for (ReportCatalogue.Entry e : catalogue.all()) {
            ReportDefinition d = e.definition();
            if (d.kind() == Kind.REPORT && (module == null || module.equals(d.module())) && visible(d)) {
                byModule.computeIfAbsent(d.module(), k -> new ArrayList<>()).add(summary(d));
            }
        }
        return byModule.entrySet().stream().map(x -> new ModuleReports(x.getKey(), List.copyOf(x.getValue())))
                .toList();
    }

    public ReportForm form(String code) {
        ReportDefinition d = require(code, null).definition();
        return new ReportForm(summary(d), d.parameters(), d.columns(), canExport(d));
    }

    // ============================================================================================ run

    public Preview preview(String code, Map<String, Object> parameters, Integer limit) {
        int max = limit == null ? 50 : Math.clamp(limit, 1, MAX_PREVIEW);
        Prepared p = prepare(code, null, parameters, List.of());
        Instant dataAsOf = clock.now();
        List<List<String>> rows = new ArrayList<>();
        boolean truncated = false;
        try {
            p.entry().provider().run(p.query(), values -> {
                if (rows.size() == max) {
                    throw new ReportLimitReached(max);
                }
                List<Object> masked = project(p, values);
                List<String> shown = new ArrayList<>(masked.size());
                for (int i = 0; i < masked.size(); i++) {
                    shown.add(Cells.text(masked.get(i), p.columns().get(i).type(), false, false));
                }
                rows.add(shown);
            });
        } catch (ReportLimitReached e) {
            truncated = true;
        }
        return new Preview(code, p.query().asOf(), dataAsOf, p.columns(), rows, truncated,
                p.query().maskLevel().name());
    }

    /** What a dataset read returned (BR-SAAS-049/050/051, D-dev4-12). */
    public record DatasetRead(String code, List<Column> columns, String maskLevel, boolean truncated) {
    }

    /** The read stopped: it ran past its time budget (D-dev4-12 load guard). */
    public static final class DatasetTimeout extends RuntimeException {

        private static final long serialVersionUID = 1L;

        DatasetTimeout() {
            super("dataset time budget exceeded", null, false, false);
        }
    }

    /**
     * The rows of a report or list as a governed dataset for the designer, dashboards and analytics (D-dev4-12 (b)):
     * the same permission, entitlement, data scope and masking as a preview (masked cells are {@code Cells.MASKED}),
     * at most {@code maxRows} rows (then {@code truncated}), stopped with {@link DatasetTimeout} past {@code budget}.
     * Values keep their Java types (numbers, dates) for aggregation.
     */
    public DatasetRead dataset(String code, Map<String, Object> parameters, int maxRows, java.time.Duration budget,
            java.util.function.Consumer<List<Object>> sink) {
        Prepared p = prepare(code, null, parameters, List.of());
        long deadline = System.nanoTime() + budget.toNanos();
        int[] count = {0};
        boolean truncated = false;
        try {
            p.entry().provider().run(p.query(), values -> {
                if (count[0] == maxRows) {
                    throw new ReportLimitReached(maxRows);
                }
                if (System.nanoTime() > deadline) {
                    throw new DatasetTimeout();
                }
                count[0]++;
                sink.accept(project(p, values));
            });
        } catch (ReportLimitReached e) {
            truncated = true;
        }
        return new DatasetRead(code, p.columns(), p.query().maskLevel().name(), truncated);
    }

    /** A catalogue report as a file. */
    public ExportFile exportReport(String code, ExportRequest request) {
        return export(code, Kind.REPORT, request);
    }

    /** A list screen as a file, with its current filters and visible columns (US-SAAS-049). */
    public ExportFile exportList(String code, ExportRequest request) {
        return export(code, Kind.LIST, request);
    }

    /**
     * Checks, in the caller's context, everything an export of {@code code} needs before it is queued (BR-SAAS-053 /
     * 048): the report exists and is visible, the caller may export it, the format, parameters and columns are valid.
     * Returns the normalised format (XLSX / CSV / PDF).
     */
    public String validateExport(String code, Kind kind, ExportRequest request) {
        ExportRequest r = request == null ? new ExportRequest(Map.of(), null, null, List.of()) : request;
        TableWriter.Format format = TableWriter.Format.parse(r.format());
        Prepared p = prepare(code, kind, r.parameters(), r.columns());
        requireExport(p.entry().definition());
        return format.name();
    }

    /**
     * The export run in the background as its requester (the bound {@code TenantContext} carries the requester's
     * user, so scope, masking and permissions are evaluated now, not when it was queued); limited by
     * {@code yhrm.reporting.async-max-rows} instead of the synchronous limit (BR-SAAS-053).
     */
    public ExportFile exportInBackground(String code, Kind kind, ExportRequest request) {
        return export(code, kind, request, true);
    }

    private void requireExport(ReportDefinition d) {
        if (!canExport(d)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "export-not-permitted", "Exporting " + d.code() + " needs "
                    + d.exportPermission(), Map.of("permission", d.exportPermission()));
        }
    }

    private ExportFile export(String code, Kind kind, ExportRequest request) {
        return export(code, kind, request, false);
    }

    private ExportFile export(String code, Kind kind, ExportRequest request, boolean background) {
        ExportRequest r = request == null ? new ExportRequest(Map.of(), null, null, List.of()) : request;
        TableWriter.Format format = TableWriter.Format.parse(r.format());
        boolean english = "en".equalsIgnoreCase(r.lang());
        Prepared p = prepare(code, kind, r.parameters(), r.columns());
        ReportDefinition d = p.entry().definition();
        requireExport(d);
        int base = background ? asyncMaxRows : maxRows;
        int limit = format == TableWriter.Format.PDF ? Math.min(base, maxPdfRows) : base;
        Instant dataAsOf = clock.now();
        Path path;
        try {
            path = Files.createTempFile("yhrm-export-", "." + format.name().toLowerCase(Locale.ROOT));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        MessageDigest sha = sha256();
        int[] count = {0};
        String mediaType;
        String extension;
        try (OutputStream file = new DigestOutputStream(Files.newOutputStream(path), sha);
                TableWriter w = TableWriter.of(format, english, file)) {
            mediaType = w.mediaType();
            extension = w.extension();
            List<TableWriter.Header> headers = p.columns().stream()
                    .map(c -> new TableWriter.Header(english ? c.labelEn() : c.labelVi(), c.type())).toList();
            w.begin(titleLines(d, p.query(), dataAsOf, english), headers);
            p.entry().provider().run(p.query(), values -> {
                if (count[0] == limit) {
                    throw new ReportLimitReached(limit);
                }
                try {
                    w.row(project(p, values));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                count[0]++;
            });
            w.finish(file);
        } catch (ReportLimitReached e) {
            delete(path);
            throw ApiException.unprocessable("export-too-large", "The result has more than " + e.limit()
                    + (background || format == TableWriter.Format.PDF ? " rows: narrow the parameters"
                            : " rows: run it as a background export or narrow the parameters"),
                    Map.of("limit", e.limit(), "background", !background && format != TableWriter.Format.PDF));
        } catch (IOException e) {
            delete(path);
            throw new UncheckedIOException(e);
        } catch (RuntimeException e) {
            delete(path);
            throw e;
        }
        long size;
        try {
            size = Files.size(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String hash = HexFormat.of().formatHex(sha.digest());
        audit(d, p.query(), format, count[0], hash, r.columns(), background);
        String stamp = LocalDateTime.ofInstant(dataAsOf, Cells.VIETNAM).format(STAMP);
        return new ExportFile(path, d.code().replace('.', '-') + "-" + stamp + "." + extension, mediaType, size,
                count[0], hash);
    }

    // ============================================================================================ helpers

    private Prepared prepare(String code, Kind kind, Map<String, Object> raw, List<String> wanted) {
        ReportCatalogue.Entry e = require(code, kind);
        ReportDefinition d = e.definition();
        Map<String, Object> values = parameters(d, raw == null ? Map.of() : raw);
        LocalDate asOf = values.get("asOf") instanceof LocalDate a ? a : clock.today();
        ScopePredicate scope = authz.scopeFor(d.permission(), asOf);
        MaskLevel level = sensitive.maskLevelFor(d.permission());
        List<Integer> indexes = new ArrayList<>();
        List<Column> columns = new ArrayList<>();
        if (wanted == null || wanted.isEmpty()) {
            for (int i = 0; i < d.columns().size(); i++) {
                indexes.add(i);
                columns.add(d.columns().get(i));
            }
        } else {
            for (String key : wanted) {
                int i = indexOf(d, key);
                if (i < 0) {
                    throw ApiException.unprocessable("unknown-column", "Report " + code + " has no column " + key);
                }
                indexes.add(i);
                columns.add(d.columns().get(i));
            }
        }
        return new Prepared(e, new ReportProvider.Query(d, values, asOf, scope, level), indexes, columns);
    }

    private static int indexOf(ReportDefinition d, String key) {
        for (int i = 0; i < d.columns().size(); i++) {
            if (d.columns().get(i).key().equals(key)) {
                return i;
            }
        }
        return -1;
    }

    /** Selected columns in order, masked by the caller's level. */
    private static List<Object> project(Prepared p, Object[] values) {
        ReportDefinition d = p.entry().definition();
        if (values.length != d.columns().size()) {
            throw new IllegalStateException("Report " + d.code() + " returned " + values.length + " values for "
                    + d.columns().size() + " columns");
        }
        MaskLevel level = p.query().maskLevel();
        List<Object> out = new ArrayList<>(p.columnIndexes().size());
        for (int i : p.columnIndexes()) {
            Column c = d.columns().get(i);
            Object v = values[i];
            boolean hide = v != null && (c.sensitivity() == Sensitivity.PII && !level.showsPii()
                    || c.sensitivity() == Sensitivity.PAY && !level.showsPay());
            out.add(hide ? Cells.MASKED : v);
        }
        return out;
    }

    private ReportCatalogue.Entry require(String code, Kind kind) {
        return catalogue.find(code).filter(e -> kind == null || e.definition().kind() == kind)
                .filter(e -> visible(e.definition()))
                .orElseThrow(() -> ApiException.notFound("report", code));
    }

    private boolean visible(ReportDefinition d) {
        if (!authz.hasPermission(d.permission())) {
            return false;
        }
        if (d.featureKey() == null) {
            return true;
        }
        Entitlements ent = entitlements.getIfAvailable();
        return ent == null || ent.isEnabled(d.featureKey(), null);
    }

    private boolean canExport(ReportDefinition d) {
        return d.exportPermission() == null || authz.hasPermission(d.exportPermission());
    }

    /** Converts the request values; unknown names, wrong types, missing required values and bad options are 422. */
    static Map<String, Object> parameters(ReportDefinition d, Map<String, Object> raw) {
        Map<String, Parameter> declared = new LinkedHashMap<>();
        d.parameters().forEach(p -> declared.put(p.name(), p));
        for (String name : raw.keySet()) {
            if (!declared.containsKey(name)) {
                throw ApiException.unprocessable("unknown-parameter", "Report " + d.code() + " has no parameter "
                        + name, Map.of("parameter", name));
            }
        }
        Map<String, Object> out = new HashMap<>();
        for (Parameter p : declared.values()) {
            Object v = raw.get(p.name());
            if (v == null || v.toString().isBlank()) {
                v = p.defaultValue();
            }
            if (v == null || v.toString().isBlank()) {
                if (p.required()) {
                    throw ApiException.unprocessable("parameter-required", "Parameter " + p.name() + " is required",
                            Map.of("parameter", p.name()));
                }
                continue;
            }
            out.put(p.name(), convert(p, v));
        }
        return out;
    }

    private static Object convert(Parameter p, Object v) {
        String s = v.toString().strip();
        try {
            return switch (p.type()) {
                case TEXT -> s;
                case DATE -> LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s);
                case MONTH -> s.length() == 7 ? YearMonth.parse(s).atDay(1) : LocalDate.parse(s).withDayOfMonth(1);
                case INTEGER -> Long.valueOf(s);
                case BOOLEAN -> {
                    if (!Set.of("true", "false").contains(s.toLowerCase(Locale.ROOT))) {
                        throw new IllegalArgumentException(s);
                    }
                    yield Boolean.valueOf(s);
                }
                case UUID -> UUID.fromString(s);
                case ENUM -> {
                    if (!p.options().contains(s)) {
                        throw ApiException.unprocessable("invalid-parameter", "Parameter " + p.name()
                                + " must be one of " + p.options(), Map.of("parameter", p.name()));
                    }
                    yield s;
                }
            };
        } catch (DateTimeParseException | IllegalArgumentException e) {
            throw ApiException.unprocessable("invalid-parameter", "Parameter " + p.name() + " is not a valid "
                    + p.type(), Map.of("parameter", p.name()));
        }
    }

    private static List<String> titleLines(ReportDefinition d, ReportProvider.Query q, Instant dataAsOf,
            boolean english) {
        List<String> lines = new ArrayList<>();
        lines.add(english ? d.nameEn() : d.nameVi());
        StringBuilder params = new StringBuilder();
        for (Parameter p : d.parameters()) {
            Object v = q.param(p.name());
            if (v != null) {
                if (!params.isEmpty()) {
                    params.append("; ");
                }
                String label = english ? p.labelEn() : p.labelVi();
                params.append(label == null ? p.name() : label).append(": ")
                        .append(Cells.text(v, ReportDefinition.ColumnType.TEXT, english, false));
            }
        }
        if (!params.isEmpty()) {
            lines.add((english ? "Parameters: " : "Tham số: ") + params);
        }
        lines.add((english ? "Data as of: " : "Dữ liệu tại thời điểm: ")
                + LocalDateTime.ofInstant(dataAsOf, Cells.VIETNAM).format(SHOWN)
                + (english ? " (Vietnam time, " : " (giờ Việt Nam, ") + d.dataSource() + ")");
        return lines;
    }

    private void audit(ReportDefinition d, ReportProvider.Query q, TableWriter.Format format, int rows, String sha,
            Collection<String> columns, boolean background) {
        Map<String, String> details = new LinkedHashMap<>();
        details.put("report", d.code());
        if (background) {
            details.put("mode", "BACKGROUND");
        }
        details.put("kind", d.kind().name());
        details.put("format", format.name());
        details.put("rows", String.valueOf(rows));
        details.put("asOf", q.asOf().toString());
        details.put("maskLevel", q.maskLevel().name());
        details.put("sha256", sha);
        q.parameters().forEach((k, v) -> details.put("param." + k, String.valueOf(v)));
        if (columns != null && !columns.isEmpty()) {
            details.put("columns", String.join(",", columns));
        }
        ExportAuditTrail trail = auditTrail.getIfAvailable();
        if (trail == null) {
            log.warn("No export audit trail: export of {} ({} rows) not audited", d.code(), rows);
            return;
        }
        // a report of HR data names people even without a classified column: always a personal-data export
        trail.record(new ExportAuditTrail.Entry("EXPORT", d.module(), "report", null, null, true, details));
    }

    private static ReportSummary summary(ReportDefinition d) {
        return new ReportSummary(d.code(), d.module(), d.kind().name(), d.nameVi(), d.nameEn(), d.descriptionVi(),
                d.descriptionEn(), d.category(), d.dataSource());
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // temporary file
        }
    }
}
