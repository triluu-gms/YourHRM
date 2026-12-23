package vn.yourhrm.payroll.internal.web.estimate;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayCostEstimates;
import vn.yourhrm.payroll.api.PayCostEstimates.Estimate;
import vn.yourhrm.payroll.api.PayCostEstimates.Request;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Pay cost estimate (BR-PAY-124, IF-PAY-P-15): gross from net or net from gross, the employee insurance, PIT and the
 * employer cost of a hypothetical monthly salary, with the legal values in force. Nothing is stored and no employee is
 * read. Always on (R2-18): served under Payroll's baseline capability, without a payroll subscription.
 */
@Baseline("baseline.pay.scales_bands")
@RestController
@RequestMapping("/api/v1/payroll/cost-estimates")
class CostEstimateController {

    private final PayCostEstimates estimates;

    CostEstimateController(PayCostEstimates estimates) {
        this.estimates = estimates;
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.ESTIMATE_RUN)
    public Estimate estimate(@RequestBody Request req) {
        return estimates.estimate(req);
    }
}
