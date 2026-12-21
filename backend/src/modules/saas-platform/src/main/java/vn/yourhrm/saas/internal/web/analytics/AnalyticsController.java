package vn.yourhrm.saas.internal.web.analytics;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.analytics.AnalyticsService;
import vn.yourhrm.saas.internal.application.analytics.AnalyticsService.DashboardRequest;
import vn.yourhrm.saas.internal.application.analytics.AnalyticsService.DashboardView;
import vn.yourhrm.saas.internal.application.analytics.AnalyticsService.DesignRequest;
import vn.yourhrm.saas.internal.application.analytics.AnalyticsService.DesignView;
import vn.yourhrm.saas.internal.application.analytics.AnalyticsService.HrMetricsView;
import vn.yourhrm.saas.internal.application.analytics.AnalyticsService.PreviewRequest;
import vn.yourhrm.saas.internal.application.analytics.AnalyticsService.Rendered;
import vn.yourhrm.saas.internal.application.analytics.AnalyticsService.RenderedWidget;
import vn.yourhrm.saas.internal.application.reporting.ReportService;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;

/** Report designer (BR-SAAS-049), role dashboards (BR-SAAS-050) and HR analytics (BR-SAAS-051). */
@RestController
@RequestMapping("/api/v1/saas/analytics")
class AnalyticsController {

    private final AnalyticsService analytics;

    AnalyticsController(AnalyticsService analytics) {
        this.analytics = analytics;
    }

    @GetMapping("/datasets")
    @RequiresPermission(SaasPermissions.REPORT_DESIGN_CREATE)
    public List<ReportService.ModuleReports> datasets() {
        return analytics.datasets();
    }

    @GetMapping("/datasets/{code}")
    @RequiresPermission(SaasPermissions.REPORT_DESIGN_CREATE)
    public ReportService.ReportForm dataset(@PathVariable String code) {
        return analytics.dataset(code);
    }

    @PostMapping("/designs/preview")
    @RequiresPermission(SaasPermissions.REPORT_DESIGN_CREATE)
    public Rendered preview(@RequestBody PreviewRequest body) {
        return analytics.preview(body);
    }

    @GetMapping("/designs")
    @RequiresPermission(SaasPermissions.REPORT_DESIGN_CREATE)
    public List<DesignView> designs() {
        return analytics.designs();
    }

    @BlockedDuringImpersonation("EXPORT")
    @PostMapping("/designs")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.REPORT_DESIGN_CREATE)
    public DesignView create(@RequestBody DesignRequest body) {
        return analytics.create(body);
    }

    @GetMapping("/designs/{id}")
    @RequiresPermission(SaasPermissions.REPORT_DESIGN_CREATE)
    public DesignView design(@PathVariable UUID id) {
        return analytics.design(id);
    }

    @BlockedDuringImpersonation("EXPORT")
    @PutMapping("/designs/{id}")
    @RequiresPermission(SaasPermissions.REPORT_DESIGN_CREATE)
    public DesignView update(@PathVariable UUID id, @RequestBody DesignRequest body) {
        return analytics.update(id, body);
    }

    @BlockedDuringImpersonation("EXPORT")
    @DeleteMapping("/designs/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(SaasPermissions.REPORT_DESIGN_CREATE)
    public void delete(@PathVariable UUID id) {
        analytics.delete(id);
    }

    @PostMapping("/designs/{id}/run")
    @RequiresPermission(SaasPermissions.REPORT_DESIGN_CREATE)
    public Rendered run(@PathVariable UUID id) {
        return analytics.run(id);
    }

    @GetMapping("/dashboards")
    @RequiresPermission(SaasPermissions.DASHBOARD_VIEW)
    public List<DashboardView> dashboards() {
        return analytics.dashboards();
    }

    /** Roles a dashboard can be shared with (D-dev4-16 (c)). */
    @GetMapping("/dashboards/audience-roles")
    @RequiresPermission(SaasPermissions.DASHBOARD_UPDATE)
    public List<TenantUserDirectory.RoleOption> audienceRoles() {
        return analytics.audienceRoles();
    }

    @GetMapping("/dashboards/{id}/render")
    @RequiresPermission(SaasPermissions.DASHBOARD_VIEW)
    public List<RenderedWidget> render(@PathVariable UUID id) {
        return analytics.render(id);
    }

    @BlockedDuringImpersonation("EXPORT")
    @PostMapping("/dashboards")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.DASHBOARD_UPDATE)
    public DashboardView createDashboard(@RequestBody DashboardRequest body) {
        return analytics.createDashboard(body);
    }

    @BlockedDuringImpersonation("EXPORT")
    @PutMapping("/dashboards/{id}")
    @RequiresPermission(SaasPermissions.DASHBOARD_UPDATE)
    public DashboardView updateDashboard(@PathVariable UUID id, @RequestBody DashboardRequest body) {
        return analytics.updateDashboard(id, body);
    }

    @BlockedDuringImpersonation("EXPORT")
    @DeleteMapping("/dashboards/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(SaasPermissions.DASHBOARD_UPDATE)
    public void deleteDashboard(@PathVariable UUID id) {
        analytics.deleteDashboard(id);
    }

    @GetMapping("/hr-metrics")
    @RequiresPermission(SaasPermissions.ANALYTICS_VIEW)
    public HrMetricsView hrMetrics(@RequestParam(required = false) String from,
            @RequestParam(required = false) String to, @RequestParam(required = false) UUID legalEntityId) {
        return analytics.hrMetrics(from, to, legalEntityId);
    }
}
