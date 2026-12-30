package vn.yourhrm.payroll.internal.web.paygroup;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.LegalEntityPayLocks.Status;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.paygroup.LegalEntityPayLockService;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Lock status of a legal entity (US-PAY-025, BR-PAY-087, IF-PAY-P-20) for screens; Core calls the api bean. */
@Entitled("module.pay")
@RestController
class LegalEntityPayLockController {

    private final LegalEntityPayLockService service;

    LegalEntityPayLockController(LegalEntityPayLockService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/payroll/legal-entities/{legalEntityId}/lock-status")
    @RequiresPermission(PayrollPermissions.PAYGROUP_VIEW)
    public Status status(@PathVariable UUID legalEntityId, @RequestParam LocalDate asOf) {
        return service.statusForUser(legalEntityId, asOf);
    }
}
