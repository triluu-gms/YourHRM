package vn.yourhrm.recruitment.internal.requisition;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.plan.PlanActualService;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/** Planning reports: R-01 headcount plan vs actual and R-02 requisition status and ageing. */
@Entitled("module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/reports")
class PlanningReportController {

    private final PlanActualService planActuals;
    private final RequisitionAgeingReport ageing;

    PlanningReportController(PlanActualService planActuals, RequisitionAgeingReport ageing) {
        this.planActuals = planActuals;
        this.ageing = ageing;
    }

    /**
     * R-01: a given plan version, or the APPROVED plan of the legal entity covering {@code date} (default today).
     * Cost figures need {@code rec.plan.cost_view} as on the plan screen.
     */
    @GetMapping("/plan-vs-actual")
    @RequiresPermission(RecruitmentPermissions.PLANNING_REPORT_VIEW)
    public PlanActualService.PlanActual planVsActual(@RequestParam(required = false) UUID planId,
            @RequestParam(required = false) UUID legalEntityId, @RequestParam(required = false) LocalDate date) {
        if (planId != null) {
            return planActuals.planActual(planId, RecruitmentPermissions.PLANNING_REPORT_VIEW);
        }
        if (legalEntityId == null) {
            throw ApiException.unprocessable("plan-or-legal-entity-required", "Give planId or legalEntityId");
        }
        return planActuals.approvedPlanActual(legalEntityId, date == null ? RequisitionService.today() : date,
                RecruitmentPermissions.PLANNING_REPORT_VIEW);
    }

    /** R-02: open requisitions (or all with {@code includeClosed}) by status, days open and approval cycle time. */
    @GetMapping("/requisition-ageing")
    @RequiresPermission(RecruitmentPermissions.PLANNING_REPORT_VIEW)
    public RequisitionAgeingReport.Report requisitionAgeing(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) UUID orgUnitId, @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "false") boolean includeClosed) {
        return ageing.report(legalEntityId, orgUnitId, status, includeClosed);
    }
}
