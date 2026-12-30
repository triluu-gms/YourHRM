package vn.yourhrm.recruitment.internal.offer;

import java.time.LocalDate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.offer.SelectionReportService.InterviewerActivity;
import vn.yourhrm.recruitment.internal.offer.SelectionReportService.OfferAnalytics;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** R-07 offer analytics and R-08 interviewer activity (default period: the last 90 days). */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/reports")
class SelectionReportController {

    private final SelectionReportService reports;

    SelectionReportController(SelectionReportService reports) {
        this.reports = reports;
    }

    @GetMapping("/offer-analytics")
    @RequiresPermission(RecruitmentPermissions.SELECTION_REPORT_VIEW)
    public OfferAnalytics offers(@RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        return reports.offers(from, to);
    }

    @GetMapping("/interviewer-activity")
    @RequiresPermission(RecruitmentPermissions.SELECTION_REPORT_VIEW)
    public InterviewerActivity interviewers(@RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        return reports.interviewers(from, to);
    }
}
