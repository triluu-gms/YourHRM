package vn.yourhrm.saas.internal.web.reporting;

import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.reporting.ReportService;
import vn.yourhrm.saas.internal.application.reporting.ReportService.ExportRequest;
import vn.yourhrm.saas.internal.application.reporting.ReportService.ReportForm;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The generic list-export contract (US-SAAS-049, formerly BR-CORE-113): the export button of every module's data
 * grid posts its current filters as {@code parameters} and its visible columns as {@code columns} (in screen order),
 * with {@code format} xlsx | csv and {@code lang} vi | en. A module offers a list for export by registering a
 * {@code ReportDefinition} of kind LIST through its {@code ReportProvider}; the list's view permission decides the
 * data scope and masking, its export permission (when declared) the right to download.
 */
@RestController
@RequestMapping("/api/v1/saas/exports/lists")
class ListExportController {

    private final ReportService reports;

    ListExportController(ReportService reports) {
        this.reports = reports;
    }

    /** The filters and columns the list export accepts. */
    @GetMapping("/{code}")
    @RequiresPermission(SaasPermissions.REPORT_EXPORT)
    public ReportForm form(@PathVariable String code) {
        return reports.form(code);
    }

    @PostMapping("/{code}")
    @RequiresPermission(SaasPermissions.REPORT_EXPORT)
    public ResponseEntity<InputStreamResource> export(@PathVariable String code,
            @RequestBody(required = false) ExportRequest body) {
        return ReportController.file(reports.exportList(code, body));
    }
}
