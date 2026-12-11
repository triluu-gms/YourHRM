package vn.yourhrm.payroll.internal.web.settlement;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.settlement.FinalSettlementService;
import vn.yourhrm.payroll.internal.application.settlement.FinalSettlementService.ItemRequest;
import vn.yourhrm.payroll.internal.application.settlement.FinalSettlementService.OpenRequest;
import vn.yourhrm.payroll.internal.application.settlement.FinalSettlementService.SettlementView;
import vn.yourhrm.payroll.internal.application.settlement.SeveranceService;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Final settlements of leavers (US-PAY-087/088). The run is created with {@code runType = FINAL_SETTLEMENT}. */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/final-settlements")
class FinalSettlementController {

    record ItemsRequest(List<ItemRequest> items) {
    }

    record ReasonRequest(String reason) {
    }

    record StatementRequest(String language) {
    }

    record SeveranceRequest(String kind, List<SeveranceService.PeriodRequest> servicePeriods) {
    }

    private final FinalSettlementService settlements;
    private final SeveranceService severance;

    FinalSettlementController(FinalSettlementService settlements, SeveranceService severance) {
        this.settlements = settlements;
        this.severance = severance;
    }

    /** US-PAY-088: (re)computes the severance / job-loss allowance, optionally with the kind and periods given. */
    @PostMapping("/{id}/severance")
    @RequiresPermission(PayrollPermissions.SETTLEMENT_UPDATE)
    public SettlementView severance(@PathVariable UUID id, @RequestBody(required = false) SeveranceRequest request) {
        return severance.recompute(id, request == null ? null : request.kind(),
                request == null ? null : request.servicePeriods());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.SETTLEMENT_UPDATE)
    public SettlementView open(@RequestBody OpenRequest request) {
        return settlements.open(request);
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.SETTLEMENT_VIEW)
    public List<SettlementView> list(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) String status) {
        return settlements.list(legalEntityId, status);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.SETTLEMENT_VIEW)
    public SettlementView get(@PathVariable UUID id) {
        return settlements.get(id);
    }

    @PutMapping("/{id}/items")
    @RequiresPermission(PayrollPermissions.SETTLEMENT_UPDATE)
    public SettlementView items(@PathVariable UUID id, @RequestBody ItemsRequest request) {
        return settlements.items(id, request == null ? List.of() : request.items());
    }

    @PostMapping("/{id}/cancel")
    @RequiresPermission(PayrollPermissions.SETTLEMENT_UPDATE)
    public SettlementView cancel(@PathVariable UUID id, @RequestBody ReasonRequest request) {
        return settlements.cancel(id, request == null ? null : request.reason());
    }

    @PostMapping("/{id}/statement")
    @RequiresPermission(PayrollPermissions.SETTLEMENT_UPDATE)
    public SettlementView statement(@PathVariable UUID id, @RequestBody(required = false) StatementRequest request) {
        return settlements.statement(id, request == null ? null : request.language());
    }
}
