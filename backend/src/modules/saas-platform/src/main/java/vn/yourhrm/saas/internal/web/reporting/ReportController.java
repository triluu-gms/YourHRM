package vn.yourhrm.saas.internal.web.reporting;

import java.util.List;
import java.util.Map;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.reporting.ExportFile;
import vn.yourhrm.saas.internal.application.reporting.ReportService;
import vn.yourhrm.saas.internal.application.reporting.ReportService.ExportRequest;
import vn.yourhrm.saas.internal.application.reporting.ReportService.ModuleReports;
import vn.yourhrm.saas.internal.application.reporting.ReportService.Preview;
import vn.yourhrm.saas.internal.application.reporting.ReportService.ReportForm;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The report catalogue of all modules (BR-SAAS-046, US-SAAS-046..048): list by module (only reports the caller may
 * run), the parameter form, a preview, and the export to xlsx / PDF / CSV. Each report also needs its own
 * permission; its data scope and field masking apply; a report the caller may not run answers 404.
 */
@RestController
@RequestMapping("/api/v1/saas/reports")
class ReportController {

    record PreviewRequest(Map<String, Object> parameters, Integer limit) {
    }

    private final ReportService reports;

    ReportController(ReportService reports) {
        this.reports = reports;
    }

    @GetMapping
    @RequiresPermission(SaasPermissions.REPORT_VIEW)
    public List<ModuleReports> catalogue(@RequestParam(name = "module", required = false) String module) {
        return reports.catalogue(module);
    }

    @GetMapping("/{code}")
    @RequiresPermission(SaasPermissions.REPORT_VIEW)
    public ReportForm form(@PathVariable String code) {
        return reports.form(code);
    }

    @PostMapping("/{code}/preview")
    @RequiresPermission(SaasPermissions.REPORT_VIEW)
    public Preview preview(@PathVariable String code, @RequestBody(required = false) PreviewRequest body) {
        return reports.preview(code, body == null ? Map.of() : body.parameters(), body == null ? null : body.limit());
    }

    /** The report as a file; audited as a personal-data export. */
    @PostMapping("/{code}/export")
    @RequiresPermission(SaasPermissions.REPORT_EXPORT)
    public ResponseEntity<InputStreamResource> export(@PathVariable String code,
            @RequestBody(required = false) ExportRequest body) {
        return file(reports.exportReport(code, body));
    }

    static ResponseEntity<InputStreamResource> file(ExportFile f) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(f.mediaType())).contentLength(f.size())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(f.fileName()).build().toString())
                .header("X-Row-Count", String.valueOf(f.rows()))
                .header("X-Content-SHA256", f.sha256())
                .body(new InputStreamResource(f.open()));
    }
}
