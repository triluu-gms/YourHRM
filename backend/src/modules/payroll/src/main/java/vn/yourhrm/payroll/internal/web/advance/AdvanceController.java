package vn.yourhrm.payroll.internal.web.advance;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.advance.AdvanceService;
import vn.yourhrm.payroll.internal.application.advance.AdvanceService.AdvanceRequest;
import vn.yourhrm.payroll.internal.application.advance.AdvanceService.AdvanceView;
import vn.yourhrm.payroll.internal.application.advance.AdvanceService.CancelRequest;
import vn.yourhrm.payroll.internal.application.advance.AdvanceService.Cap;
import vn.yourhrm.payroll.internal.application.advance.AdvanceService.PaidRequest;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Salary advance requests (BR-PAY-090): C&amp;B and ESS. Approval is the loan workflow. */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll")
class AdvanceController {

    private final AdvanceService service;

    AdvanceController(AdvanceService service) {
        this.service = service;
    }

    @GetMapping("/advances")
    @RequiresPermission(PayrollPermissions.ADVANCE_VIEW)
    public List<AdvanceView> list(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) UUID employmentId, @RequestParam(required = false) String status) {
        return service.list(legalEntityId, employmentId, status);
    }

    @GetMapping("/advances/{id}")
    @RequiresPermission(PayrollPermissions.ADVANCE_VIEW)
    public AdvanceView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @GetMapping("/advances/cap")
    @RequiresPermission(PayrollPermissions.ADVANCE_VIEW)
    public Cap cap(@RequestParam UUID employmentId, @RequestParam LocalDate deductionMonth) {
        return service.cap(employmentId, deductionMonth);
    }

    @PostMapping("/advances")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.ADVANCE_UPDATE)
    public AdvanceView request(@RequestBody AdvanceRequest request) {
        return service.request(request);
    }

    @PostMapping("/advances/{id}/paid")
    @RequiresPermission(PayrollPermissions.ADVANCE_UPDATE)
    public AdvanceView paid(@PathVariable UUID id, @RequestBody(required = false) PaidRequest request) {
        return service.markPaid(id, request);
    }

    @PostMapping("/advances/{id}/cancel")
    @RequiresPermission(PayrollPermissions.ADVANCE_UPDATE)
    public AdvanceView cancel(@PathVariable UUID id, @RequestBody(required = false) CancelRequest request) {
        return service.cancel(id, request);
    }

    // ============================================================================================ ESS

    @GetMapping("/ess/advances")
    @RequiresPermission(PayrollPermissions.ADVANCE_SELF)
    public List<AdvanceView> mine(@RequestParam UUID employmentId) {
        return service.mine(employmentId);
    }

    @GetMapping("/ess/advances/cap")
    @RequiresPermission(PayrollPermissions.ADVANCE_SELF)
    public Cap myCap(@RequestParam UUID employmentId, @RequestParam LocalDate deductionMonth) {
        return service.myCap(employmentId, deductionMonth);
    }

    @PostMapping("/ess/advances")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.ADVANCE_SELF)
    public AdvanceView requestMine(@RequestBody AdvanceRequest request) {
        return service.requestMine(request);
    }

    @PostMapping("/ess/advances/{id}/cancel")
    @RequiresPermission(PayrollPermissions.ADVANCE_SELF)
    public AdvanceView cancelMine(@PathVariable UUID id, @RequestBody(required = false) CancelRequest request) {
        return service.cancelMine(id, request);
    }
}
