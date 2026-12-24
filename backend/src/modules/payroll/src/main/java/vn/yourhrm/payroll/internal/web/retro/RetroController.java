package vn.yourhrm.payroll.internal.web.retro;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.retro.RetroService;
import vn.yourhrm.payroll.internal.application.retro.RetroService.CaseView;
import vn.yourhrm.payroll.internal.application.retro.RetroService.DetectResult;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Retro work items (US-PAY-085/086): detection, the list and cancellation. */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/retro")
class RetroController {

    record DetectRequest(UUID legalEntityId) {
    }

    record CancelRequest(String reason) {
    }

    private final RetroService retro;
    private final EntitlementCheck entitlement;

    RetroController(RetroService retro, EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.retro = retro;
    }

    @PostMapping("/detect")
    @RequiresPermission(PayrollPermissions.RUN_UPDATE)
    public DetectResult detect(@RequestBody(required = false) DetectRequest request) {
        entitlement.requireChange("module.pay", request == null ? null : request.legalEntityId());
        return retro.detect(request == null ? null : request.legalEntityId());
    }

    @GetMapping("/cases")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public List<CaseView> cases(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) UUID employmentId, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID targetRunId) {
        return retro.list(legalEntityId, employmentId, status, targetRunId);
    }

    @GetMapping("/report")
    @RequiresPermission(PayrollPermissions.RUN_VIEW)
    public List<RetroService.ItemView> report(
            @RequestParam(required = false) UUID targetRunId, @RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) java.time.LocalDate fromMonth,
            @RequestParam(required = false) java.time.LocalDate toMonth) {
        return retro.report(targetRunId, legalEntityId, fromMonth, toMonth);
    }

    @PostMapping("/cases/{id}/cancel")
    @RequiresPermission(PayrollPermissions.RUN_UPDATE)
    public CaseView cancel(@PathVariable UUID id, @RequestBody CancelRequest request) {
        return retro.cancel(id, request == null ? null : request.reason());
    }
}
