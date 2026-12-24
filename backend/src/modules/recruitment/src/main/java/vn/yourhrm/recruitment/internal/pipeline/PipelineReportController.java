package vn.yourhrm.recruitment.internal.pipeline;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.pipeline.PipelineReports.Filter;
import vn.yourhrm.recruitment.internal.pipeline.PipelineReports.Funnel;
import vn.yourhrm.recruitment.internal.pipeline.PipelineReports.RejectionRow;
import vn.yourhrm.recruitment.internal.pipeline.PipelineReports.TimeToFill;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Reports R-03 funnel, R-04 time-to-fill / time-in-stage, R-09 rejection reasons (no candidate PII). */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/reports")
class PipelineReportController {

    private final PipelineReports reports;

    PipelineReportController(PipelineReports reports) {
        this.reports = reports;
    }

    @GetMapping("/funnel")
    @RequiresPermission(RecruitmentPermissions.PIPELINE_REPORT_VIEW)
    public Funnel funnel(@RequestParam(required = false) UUID openingId,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return reports.funnel(new Filter(openingId, from, to));
    }

    @GetMapping("/time-to-fill")
    @RequiresPermission(RecruitmentPermissions.PIPELINE_REPORT_VIEW)
    public TimeToFill timeToFill(@RequestParam(required = false) UUID openingId,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return reports.timeToFill(new Filter(openingId, from, to));
    }

    @GetMapping("/rejection-reasons")
    @RequiresPermission(RecruitmentPermissions.PIPELINE_REPORT_VIEW)
    public List<RejectionRow> rejections(@RequestParam(required = false) UUID openingId,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return reports.rejections(new Filter(openingId, from, to));
    }
}
