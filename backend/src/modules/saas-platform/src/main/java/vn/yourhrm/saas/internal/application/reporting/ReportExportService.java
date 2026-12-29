package vn.yourhrm.saas.internal.application.reporting;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.ExportAuditTrail;
import vn.yourhrm.saas.api.ReportDefinition.Kind;
import vn.yourhrm.saas.internal.application.lifecycle.LifecycleJobs;
import vn.yourhrm.saas.internal.application.reporting.ReportService.ExportRequest;
import vn.yourhrm.saas.internal.domain.reporting.ReportNoticeFields;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.reporting.ReportExportStore;
import vn.yourhrm.saas.internal.infra.reporting.ReportExportStore.ExportRow;
import vn.yourhrm.saas.internal.infra.reporting.ReportExportStore.NewExport;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.storage.ObjectStorage;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Background report and list exports (BR-SAAS-053).
 * <ul>
 * <li><b>Request.</b> Everything is checked in the caller's context before the export is queued (report visible,
 * export permission, format, parameters, columns); the row keeps the request and the requester.</li>
 * <li><b>Run.</b> The worker ({@link LifecycleJobs} pass, or {@link #drain}) claims the oldest QUEUED export across
 * tenants (SKIP LOCKED) and runs it in a {@code TenantContext} carrying the REQUESTER's user: permissions, data scope
 * and masking are those the requester holds when it runs (a requester who lost the right gets a FAILED export, never
 * data). Limit {@code yhrm.reporting.async-max-rows}.</li>
 * <li><b>File.</b> Stored under {@code <tenant>/report-exports/<id>/}, downloadable by the requester only through a
 * 5-minute signed link, for {@code yhrm.saas.lifecycle.report-file-days} (default 7); then EXPIRED and deleted.</li>
 * <li><b>Audit.</b> The export itself is audited by {@link ReportService} as a personal-data export (who, report,
 * parameters, rows, mode BACKGROUND); each download is audited too.</li>
 * <li><b>Notice.</b> The requester is notified in-app when the file is ready ({@code saas.ReportExportReady}).</li>
 * </ul>
 */
@Service
@org.springframework.core.annotation.Order(20)
public class ReportExportService implements LifecycleJobs.LifecycleTask {

    private static final Logger log = LoggerFactory.getLogger(ReportExportService.class);
    static final Duration LINK_TTL = Duration.ofMinutes(5);
    static final Duration STALE = Duration.ofMinutes(30);
    static final int MAX_ATTEMPTS = 3;
    static final int PER_PASS = 50;
    private static final int MAX_ERROR = 500;

    /** A download of the requester's own file. */
    public record Download(URI url, String fileName, String sha256, Instant linkExpiresAt, Instant fileExpiresAt) {
    }

    private final ReportService reports;
    private final ReportCatalogue catalogue;
    private final ReportExportStore store;
    private final ObjectProvider<ObjectStorage> storage;
    private final ObjectProvider<ExportAuditTrail> auditTrail;
    private final ObjectProvider<TenantNotices> notices;
    private final JsonMapper json;
    private final TransactionTemplate saasTx;
    private final TransactionTemplate platformTx;
    private final int fileDays;

    ReportExportService(ReportService reports, ReportCatalogue catalogue, ReportExportStore store, ObjectProvider<ObjectStorage> storage,
            ObjectProvider<ExportAuditTrail> auditTrail, ObjectProvider<TenantNotices> notices, JsonMapper json,
            @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm,
            @Value("${yhrm.saas.lifecycle.report-file-days:7}") int fileDays) {
        this.reports = reports;
        this.catalogue = catalogue;
        this.store = store;
        this.storage = storage;
        this.auditTrail = auditTrail;
        this.notices = notices;
        this.json = json;
        this.saasTx = new TransactionTemplate(saasTm);
        this.platformTx = new TransactionTemplate(platformTm);
        this.fileDays = fileDays;
    }

    // ============================================================================================ requester

    /** Queues a background export of a catalogue report ({@code REPORT}) or a list screen ({@code LIST}). */
    public ExportRow request(String code, Kind kind, ExportRequest request) {
        UUID user = requireUser();
        ExportRequest r = normalise(request);
        String format = reports.validateExport(code, kind, r);
        ExportRow row = saasTx.execute(st -> store.export(store.insert(new NewExport(code, kind.name(),
                write(r.parameters()), r.columns(), format, r.lang(), user, null))).orElseThrow());
        log.info("Background export {} of {} queued", row.id(), code);
        return row;
    }

    /** The caller's exports, newest first. */
    public List<ExportRow> mine(Integer limit) {
        UUID user = requireUser();
        int n = limit == null ? 50 : Math.clamp(limit, 1, 200);
        return saasTx.execute(st -> store.exportsOf(user, n));
    }

    /** A signed link to the caller's own READY file; counted and audited. Someone else's export is a 404. */
    public Download download(UUID id) {
        UUID user = requireUser();
        ExportRow r = saasTx.execute(st -> {
            ExportRow row = store.export(id).filter(x -> user.equals(x.requestedBy()))
                    .orElseThrow(() -> ApiException.notFound("report-export", id));
            if (!"READY".equals(row.status()) || row.expiresAt() == null || !row.expiresAt().isAfter(Instant.now())) {
                throw ApiException.conflict("export-not-ready", "The export is " + row.status());
            }
            store.countDownload(id);
            return row;
        });
        ObjectStorage s = requireStorage();
        URI url = s.signedDownloadUrl(r.tenantId(), r.objectKey(), r.fileName(), r.mediaType(), LINK_TTL);
        audit(r, "DOWNLOAD");
        return new Download(url, r.fileName(), r.sha256(), Instant.now().plus(LINK_TTL), r.expiresAt());
    }

    private void audit(ExportRow r, String event) {
        ExportAuditTrail trail = auditTrail.getIfAvailable();
        if (trail == null) {
            log.warn("No export audit trail: report export {} {} not audited", r.id(), event);
            return;
        }
        Map<String, String> d = new LinkedHashMap<>();
        d.put("event", event);
        d.put("report", r.reportCode());
        d.put("format", r.format());
        d.put("rows", String.valueOf(r.rowCount()));
        d.put("sha256", String.valueOf(r.sha256()));
        trail.record(new ExportAuditTrail.Entry("EXPORT", "saas", "report_export", r.id(), null, true, d));
    }

    // ============================================================================================ worker

    @Override
    public String name() {
        return "reportExports";
    }

    /** One pass: expiry, then up to {@value #PER_PASS} queued exports. */
    @Override
    public int run() {
        expire();
        int n = 0;
        while (n < PER_PASS && runOnce()) {
            n++;
        }
        return n;
    }

    /** Builds every queued export (tests, catching up); returns how many were attempted. */
    public int drain() {
        int n = 0;
        while (runOnce()) {
            n++;
        }
        return n;
    }

    /** Builds the next queued export; false when there was none. */
    public boolean runOnce() {
        Instant stale = Instant.now().minus(STALE);
        Optional<ExportRow> claimed = platform("report-export-claim", () -> platformTx.execute(st -> {
            store.failExhausted(MAX_ATTEMPTS, stale);
            return store.claim(stale, MAX_ATTEMPTS);
        }));
        if (claimed.isEmpty()) {
            return false;
        }
        ExportRow r = claimed.get();
        try {
            build(r);
        } catch (ApiException e) {
            // a business refusal (permission lost, report gone, too large): final, the requester sees why
            finish(r, false, e.code(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("Report export {} of tenant {} failed", r.id(), r.tenantId(), e);
            finish(r, false, "export-failed", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private void build(ExportRow r) {
        ObjectStorage s = requireStorage();
        Map<String, Object> params = r.parameters() == null ? Map.of() : json.readValue(r.parameters(), Map.class);
        ExportRequest request = new ExportRequest(params, r.format(), r.lang(), r.columns());
        TenantContext requester = new TenantContext(r.tenantId(), r.requestedBy(), null, "report-export:" + r.id(),
                r.lang());
        ExportFile f = call(() -> TenantContext.callWith(requester,
                () -> reports.exportInBackground(r.reportCode(), Kind.valueOf(r.kind()), request)));
        byte[] bytes = f.readAndDiscard();
        String key = r.tenantId() + "/report-exports/" + r.id() + "/" + f.fileName();
        s.put(r.tenantId(), key, f.mediaType(), bytes, false);
        Instant expires = Instant.now().plus(Duration.ofDays(fileDays));
        platform("report-export-ready", () -> platformTx.execute(st -> {
            store.ready(r.tenantId(), r.id(), key, f.fileName(), f.mediaType(), f.rows(), f.size(), f.sha256(),
                    expires);
            if (r.scheduleId() != null) {
                store.scheduleOutcome(r.tenantId(), r.scheduleId(), r.id(), "READY");
            }
            return null;
        }));
        notifyReady(r, params, expires);
        log.info("Report export {} of {} ready: {} rows, {} bytes", r.id(), r.reportCode(), f.rows(), f.size());
    }

    private void finish(ExportRow r, boolean ok, String code, String error) {
        String cut = error == null ? null : error.length() > MAX_ERROR ? error.substring(0, MAX_ERROR) : error;
        platform("report-export-failed", () -> platformTx.execute(st -> {
            store.failed(r.tenantId(), r.id(), code, cut);
            if (r.scheduleId() != null) {
                store.scheduleOutcome(r.tenantId(), r.scheduleId(), r.id(), ok ? "READY" : "FAILED");
            }
            return null;
        }));
    }

    /** D-dev2-15: the report's name, the data period and the link; no figures (not even the row count), no names. */
    private void notifyReady(ExportRow r, Map<String, Object> params, Instant expires) {
        TenantNotices n = notices.getIfAvailable();
        if (n == null || r.requestedBy() == null) {
            return;
        }
        try {
            TenantContext.callWith(new TenantContext(r.tenantId(), null, "report-export", r.id().toString(), null),
                    () -> n.notifyUsers(new TenantNotices.Notice(TenantNotices.REPORT_EXPORT_READY,
                            vn.yourhrm.saas.api.SaasPermissions.REPORT_EXPORT,
                            Map.of("report", reportName(r), "period", ReportNoticeFields.period(params,
                                    java.time.LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh"))),
                                    "expiresAt", expires.toString()),
                            "saas.report_export", r.id(), "/saas/report-exports", "report-export:" + r.id()),
                            List.of(r.requestedBy())));
        } catch (Exception e) {
            log.warn("Could not notify the requester of report export {}: {}", r.id(), e.getClass().getSimpleName());
        }
    }

    private String reportName(ExportRow r) {
        return catalogue.find(r.reportCode()).map(e -> "en".equals(r.lang()) ? e.definition().nameEn()
                : e.definition().nameVi()).orElse(r.reportCode());
    }

    /** READY files past their window: EXPIRED and deleted. Returns how many. */
    public int expire() {
        List<String[]> expired = platform("report-export-expiry", () -> platformTx.execute(st -> store.expire()));
        ObjectStorage s = storage.getIfAvailable();
        for (String[] x : expired) {
            if (s != null && x[1] != null) {
                s.deletePrefix(UUID.fromString(x[0]), x[1].substring(0, x[1].lastIndexOf('/') + 1));
            }
        }
        return expired.size();
    }

    // ============================================================================================ helpers

    static ExportRequest normalise(ExportRequest r) {
        if (r == null) {
            return new ExportRequest(Map.of(), "xlsx", "vi", List.of());
        }
        String lang = "en".equalsIgnoreCase(r.lang()) ? "en" : "vi";
        return new ExportRequest(r.parameters() == null ? Map.of() : r.parameters(), r.format(), lang,
                r.columns() == null ? List.of() : r.columns());
    }

    String write(Map<String, Object> parameters) {
        return json.writeValueAsString(parameters == null ? Map.of() : parameters);
    }

    private static UUID requireUser() {
        UUID user = TenantContext.current().userAccountId();
        if (user == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "user-required", "A background export needs a tenant user");
        }
        return user;
    }

    private ObjectStorage requireStorage() {
        ObjectStorage s = storage.getIfAvailable();
        if (s == null) {
            throw new IllegalStateException("No object storage configured");
        }
        return s;
    }

    private static <T> T platform(String purpose, Callable<T> op) {
        return call(() -> PlatformContext.isBound() ? op.call() : PlatformContext.call(purpose, op));
    }

    private static <T> T call(Callable<T> op) {
        try {
            return op.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
