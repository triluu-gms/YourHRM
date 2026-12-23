package vn.yourhrm.recruitment.internal.cost;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.HiringStatistics.HireCount;
import vn.yourhrm.recruitment.api.HiringStatistics.Usage;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.cost.CostService.CostCommand;
import vn.yourhrm.recruitment.internal.cost.CostService.CostView;
import vn.yourhrm.recruitment.internal.cost.HiringReports.Report;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/** Recruitment cost (BR-REC-058) and hiring reports R-05, R-06, R-10..R-13, P14, P16. */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment")
class CostController {

    private final CostService costs;
    private final HiringReports reports;

    CostController(CostService costs, HiringReports reports) {
        this.costs = costs;
        this.reports = reports;
    }

    record ReasonRequest(String reason) {
    }

    @GetMapping("/costs")
    @RequiresPermission(RecruitmentPermissions.COST_VIEW)
    public List<CostView> list(@RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to, @RequestParam(required = false) String category) {
        return costs.list(from, to, category);
    }

    @GetMapping("/costs/{id}")
    @RequiresPermission(RecruitmentPermissions.COST_VIEW)
    public CostView get(@PathVariable UUID id) {
        return costs.get(id);
    }

    @PostMapping("/costs")
    @RequiresPermission(RecruitmentPermissions.COST_UPDATE)
    public CostView create(@RequestBody CostCommand cmd) {
        return costs.create(cmd);
    }

    @PostMapping("/costs/{id}/void")
    @RequiresPermission(RecruitmentPermissions.COST_UPDATE)
    public CostView voidCost(@PathVariable UUID id, @RequestBody ReasonRequest r) {
        return costs.voidCost(id, r.reason());
    }

    @GetMapping("/reports/{code}")
    @RequiresPermission(RecruitmentPermissions.HIRING_REPORT_VIEW)
    public Report report(@PathVariable String code, @RequestParam LocalDate from, @RequestParam LocalDate to,
            @RequestParam(required = false, defaultValue = "source") String dimension) {
        if (!to.isAfter(from)) {
            throw ApiException.unprocessable("invalid-period", "to (exclusive) must be after from");
        }
        return switch (code) {
            case "source-effectiveness" -> reports.sourceEffectiveness(from, to);
            case "cost" -> reports.cost(from, to);
            case "referrals" -> reports.referrals(from, to);
            case "diversity" -> reports.diversity(from, to);
            case "privacy" -> reports.privacy(from, to);
            case "quality-of-hire" -> reports.qualityOfHire(from, to, dimension);
            default -> throw ApiException.notFound("Report", code);
        };
    }

    @GetMapping("/statistics/hires")
    @RequiresPermission(RecruitmentPermissions.HIRING_REPORT_VIEW)
    public List<HireCount> hires(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return reports.hires(from, to);
    }

    @GetMapping("/statistics/usage")
    @RequiresPermission(RecruitmentPermissions.HIRING_REPORT_VIEW)
    public Usage usage() {
        return reports.usage();
    }
}
