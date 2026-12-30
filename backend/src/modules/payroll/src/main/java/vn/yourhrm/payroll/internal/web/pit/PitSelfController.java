package vn.yourhrm.payroll.internal.web.pit;

import vn.yourhrm.shared.auth.api.AllowedWhileSuspended;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService.CertificateView;
import vn.yourhrm.payroll.internal.application.pit.PitSelfService;
import vn.yourhrm.payroll.internal.application.pit.PitSelfService.DependantDeductions;
import vn.yourhrm.payroll.internal.application.pit.PitSelfService.IncomeSummary;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The employee's own PIT pages on ESS (US-PAY-098): withholding certificates and their PDF, the annual income summary
 * and the dependant deductions applied. SELF scope on the employment; anyone else's is not found.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/pit/ess")
@AllowedWhileSuspended(reason = "the employee's own PIT withholding certificate (US-SAAS-002 allow-list)")
class PitSelfController {

    private final PitSelfService self;

    PitSelfController(PitSelfService self) {
        this.self = self;
    }

    @GetMapping("/certificates")
    @RequiresPermission(PayrollPermissions.PIT_SELF)
    public List<CertificateView> certificates(@RequestParam UUID employmentId) {
        return self.certificates(employmentId);
    }

    @GetMapping("/certificates/{id}/pdf")
    @RequiresPermission(PayrollPermissions.PIT_SELF)
    public Documents.DownloadLink certificatePdf(@PathVariable UUID id) {
        return self.certificatePdf(id);
    }

    @GetMapping("/income-summary")
    @RequiresPermission(PayrollPermissions.PIT_SELF)
    public IncomeSummary incomeSummary(@RequestParam UUID employmentId, @RequestParam int taxYear) {
        return self.incomeSummary(employmentId, taxYear);
    }

    @GetMapping("/dependant-deductions")
    @RequiresPermission(PayrollPermissions.PIT_SELF)
    public DependantDeductions dependantDeductions(@RequestParam UUID employmentId, @RequestParam int taxYear) {
        return self.dependantDeductions(employmentId, taxYear);
    }
}
