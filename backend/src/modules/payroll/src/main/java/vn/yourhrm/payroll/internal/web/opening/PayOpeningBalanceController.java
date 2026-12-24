package vn.yourhrm.payroll.internal.web.opening;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.opening.ComparisonElementService;
import vn.yourhrm.payroll.internal.application.opening.ComparisonElementService.ElementsView;
import vn.yourhrm.payroll.internal.application.opening.OpeningReportService;
import vn.yourhrm.payroll.internal.application.opening.OpeningReportService.Report;
import vn.yourhrm.payroll.internal.application.opening.OpeningReportService.SignoffRequest;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Payroll opening balances (EP-PAY-12): the reconciliation report and its sign-off (US-PAY-106), and the element codes
 * and column mapping of the pre-go-live comparison (US-PAY-108). The loads themselves are Core import jobs of the
 * types OB_YTD_PAYROLL, OB_SI_HISTORY and OB_LOAN.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/opening-balances")
class PayOpeningBalanceController {

    private final OpeningReportService reports;
    private final ComparisonElementService comparison;

    PayOpeningBalanceController(OpeningReportService reports, ComparisonElementService comparison) {
        this.reports = reports;
        this.comparison = comparison;
    }

    @GetMapping("/report")
    @RequiresPermission(PayrollPermissions.OPENING_LOAD)
    public Report report(@RequestParam UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate goLiveMonth) {
        return reports.report(legalEntityId, goLiveMonth);
    }

    @PostMapping("/sign-off")
    @RequiresPermission(PayrollPermissions.OPENING_SIGNOFF)
    public Report signOff(@RequestBody SignoffRequest r) {
        return reports.signOff(r);
    }

    @GetMapping("/comparison-elements")
    @RequiresPermission(PayrollPermissions.OPENING_LOAD)
    public ElementsView comparisonElements(@RequestParam UUID legalEntityId) {
        return comparison.view(legalEntityId);
    }
}
