package vn.yourhrm.payroll.internal.web.paygroup;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupAccessService;
import vn.yourhrm.payroll.internal.application.paygroup.PayGroupAccessService.AccessList;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Named users of a confidential pay group (US-PAY-109, BR-PAY-120). */
@Entitled(value = "module.pay", legalEntityOf = "pay.pay-group", recordParam = "payGroupId")
@RestController
@RequestMapping("/api/v1/payroll/pay-groups/{payGroupId}/access")
class PayGroupAccessController {

    record AccessRequest(UUID userAccountId, String note) {
    }

    private final PayGroupAccessService service;

    PayGroupAccessController(PayGroupAccessService service) {
        this.service = service;
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.PAYGROUP_CONFIDENTIAL)
    public AccessList list(@PathVariable UUID payGroupId) {
        return service.list(payGroupId);
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.PAYGROUP_CONFIDENTIAL)
    public AccessList add(@PathVariable UUID payGroupId, @RequestBody AccessRequest request) {
        return service.add(payGroupId, request == null ? null : request.userAccountId(),
                request == null ? null : request.note());
    }

    @DeleteMapping("/{userAccountId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(PayrollPermissions.PAYGROUP_CONFIDENTIAL)
    public void remove(@PathVariable UUID payGroupId, @PathVariable UUID userAccountId) {
        service.remove(payGroupId, userAccountId);
    }
}
