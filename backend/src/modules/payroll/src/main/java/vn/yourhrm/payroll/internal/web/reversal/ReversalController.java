package vn.yourhrm.payroll.internal.web.reversal;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.reversal.ReversalService;
import vn.yourhrm.payroll.internal.application.reversal.ReversalService.ReversalView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Reversal of a PAID / CLOSED run (BR-PAY-079): the request with its reason, the list of a run's requests and the
 * withdrawal of a pending one. The second approval happens in Core's workflow inbox ({@code pay.RUN_REVERSAL}).
 */
@Entitled(value = "module.pay", legalEntityOf = "pay.run", recordParam = "runId")
@RestController
@RequestMapping("/api/v1/payroll/runs/{runId}/reversals")
class ReversalController {

    record ReasonBody(String reason) {
    }

    private final ReversalService reversals;

    ReversalController(ReversalService reversals) {
        this.reversals = reversals;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.RUN_REVERSE)
    public ReversalView request(@PathVariable UUID runId, @RequestBody(required = false) ReasonBody body) {
        return reversals.request(runId, body == null ? null : body.reason());
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public List<ReversalView> list(@PathVariable UUID runId) {
        return reversals.list(runId);
    }

    @PostMapping("/{requestId}/withdraw")
    @RequiresPermission(PayrollPermissions.RUN_REVERSE)
    public ReversalView withdraw(@PathVariable UUID runId, @PathVariable UUID requestId) {
        return reversals.withdraw(runId, requestId);
    }
}
