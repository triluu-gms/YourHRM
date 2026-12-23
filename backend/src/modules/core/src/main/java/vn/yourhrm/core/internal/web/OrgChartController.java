package vn.yourhrm.core.internal.web;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.OrgChartService;
import vn.yourhrm.core.internal.application.OrgChartService.OrgChart;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** The interactive org chart (BR-CORE-016; Dev1 core-p2), scoped by {@code core.org_chart.view}. */
@RestController
@RequestMapping("/api/v1/core/org-chart")
class OrgChartController {

    private final OrgChartService chart;

    OrgChartController(OrgChartService chart) {
        this.chart = chart;
    }

    @GetMapping
    @RequiresPermission(CorePermissions.ORG_CHART_VIEW)
    public OrgChart chart(
            @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(name = "root", required = false) UUID root,
            @RequestParam(name = "positions", defaultValue = "false") boolean positions) {
        return chart.chart(asOf, root, positions);
    }
}
