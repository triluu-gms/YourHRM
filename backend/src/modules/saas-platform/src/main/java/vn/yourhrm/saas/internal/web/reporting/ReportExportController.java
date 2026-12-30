package vn.yourhrm.saas.internal.web.reporting;

import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.ReportDefinition.Kind;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.reporting.ReportExportService;
import vn.yourhrm.saas.internal.application.reporting.ReportExportService.Download;
import vn.yourhrm.saas.internal.application.reporting.ReportScheduleService;
import vn.yourhrm.saas.internal.application.reporting.ReportScheduleService.ScheduleRequest;
import vn.yourhrm.saas.internal.application.reporting.ReportService.ExportRequest;
import vn.yourhrm.saas.internal.infra.reporting.ReportExportStore.ExportRow;
import vn.yourhrm.saas.internal.infra.reporting.ReportExportStore.ScheduleRow;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Background exports (BR-SAAS-053) and scheduled reports (BR-SAAS-048) of the caller: queue a report or a list export,
 * "My exports" with a signed download of one's own file, and one's report schedules. Everything is the caller's own:
 * someone else's export or schedule answers 404.
 */
@RestController
class ReportExportController {

    /** An export as the screens show it (parameters as an object). */
    record ExportView(UUID id, String reportCode, String kind, Map<String, Object> parameters, List<String> columns,
            String format, String lang, String status, UUID scheduleId, Instant requestedAt, Instant startedAt,
            Instant completedAt, String fileName, Integer rowCount, Long sizeBytes, String sha256, Instant expiresAt,
            int downloadCount, String errorCode, String error) {
    }

    record ScheduleView(UUID id, String name, String reportCode, Map<String, Object> parameters, List<String> columns,
            String format, String lang, String frequency, Integer dayOfWeek, Integer dayOfMonth, LocalTime runTime,
            String channel, boolean active, Instant nextRunAt, Instant lastRunAt, UUID lastExportId,
            String lastStatus, Instant createdAt, Instant pausedAt, String pausedReason, UUID legalEntityId) {
    }

    record Active(boolean active) {
    }

    private final ReportExportService exports;
    private final ReportScheduleService schedules;
    private final JsonMapper json;

    ReportExportController(ReportExportService exports, ReportScheduleService schedules, JsonMapper json) {
        this.exports = exports;
        this.schedules = schedules;
        this.json = json;
    }

    // ------------------------------------------------------------------------------------ background exports

    @PostMapping("/api/v1/saas/report-exports/reports/{code}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @RequiresPermission(SaasPermissions.REPORT_EXPORT)
    public ExportView queueReport(@PathVariable String code, @RequestBody(required = false) ExportRequest body) {
        return view(exports.request(code, Kind.REPORT, body));
    }

    @PostMapping("/api/v1/saas/report-exports/lists/{code}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @RequiresPermission(SaasPermissions.REPORT_EXPORT)
    public ExportView queueList(@PathVariable String code, @RequestBody(required = false) ExportRequest body) {
        return view(exports.request(code, Kind.LIST, body));
    }

    @GetMapping("/api/v1/saas/report-exports")
    @RequiresPermission(SaasPermissions.REPORT_EXPORT)
    public List<ExportView> mine(@RequestParam(required = false) Integer limit) {
        return exports.mine(limit).stream().map(this::view).toList();
    }

    @GetMapping("/api/v1/saas/report-exports/{id}/download")
    @RequiresPermission(SaasPermissions.REPORT_EXPORT)
    public Download download(@PathVariable UUID id) {
        return exports.download(id);
    }

    // ------------------------------------------------------------------------------------ schedules

    @GetMapping("/api/v1/saas/report-schedules")
    @RequiresPermission(SaasPermissions.REPORT_SCHEDULE_UPDATE)
    public List<ScheduleView> schedules() {
        return schedules.mine().stream().map(this::view).toList();
    }

    @PostMapping("/api/v1/saas/report-schedules")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.REPORT_SCHEDULE_UPDATE)
    public ScheduleView create(@RequestBody ScheduleRequest body) {
        return view(schedules.create(body));
    }

    @PutMapping("/api/v1/saas/report-schedules/{id}")
    @RequiresPermission(SaasPermissions.REPORT_SCHEDULE_UPDATE)
    public ScheduleView update(@PathVariable UUID id, @RequestBody ScheduleRequest body) {
        return view(schedules.update(id, body));
    }

    @PostMapping("/api/v1/saas/report-schedules/{id}/active")
    @RequiresPermission(SaasPermissions.REPORT_SCHEDULE_UPDATE)
    public ScheduleView setActive(@PathVariable UUID id, @RequestBody Active body) {
        return view(schedules.setActive(id, body != null && body.active()));
    }

    @PostMapping("/api/v1/saas/report-schedules/{id}/run")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @RequiresPermission(SaasPermissions.REPORT_SCHEDULE_UPDATE)
    public ExportView runNow(@PathVariable UUID id) {
        return view(schedules.runNow(id));
    }

    // ------------------------------------------------------------------------------------ mapping

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(String text) {
        return text == null ? Map.of() : json.readValue(text, Map.class);
    }

    private ExportView view(ExportRow r) {
        return new ExportView(r.id(), r.reportCode(), r.kind(), map(r.parameters()), r.columns(), r.format(),
                r.lang(), r.status(), r.scheduleId(), r.requestedAt(), r.startedAt(), r.completedAt(), r.fileName(),
                r.rowCount(), r.sizeBytes(), r.sha256(), r.expiresAt(), r.downloadCount(), r.errorCode(), r.error());
    }

    private ScheduleView view(ScheduleRow s) {
        return new ScheduleView(s.id(), s.name(), s.reportCode(), map(s.parameters()), s.columns(), s.format(),
                s.lang(), s.frequency(), s.dayOfWeek(), s.dayOfMonth(), s.runTime(), s.channel(), s.active(),
                s.nextRunAt(), s.lastRunAt(), s.lastExportId(), s.lastStatus(), s.createdAt(), s.pausedAt(),
                s.pausedReason(), s.legalEntityId());
    }
}
