package vn.yourhrm.payroll.internal.web.payslip;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.payslip.PayslipSelfService;
import vn.yourhrm.payroll.internal.application.payslip.PayslipService.PayslipView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The employee's own payslips on ESS (US-PAY-094): history, content and PDF. SELF scope on the employment; anyone
 * else's is not found.
 */
@RestController
@RequestMapping("/api/v1/payroll/payslips/ess")
class PayslipSelfController {

    private final PayslipSelfService self;

    PayslipSelfController(PayslipSelfService self) {
        this.self = self;
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.PAYSLIP_SELF)
    public List<PayslipView> list(@RequestParam UUID employmentId) {
        return self.list(employmentId);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.PAYSLIP_SELF)
    public PayslipView get(@PathVariable UUID id) {
        return self.get(id);
    }

    @GetMapping("/{id}/pdf")
    @RequiresPermission(PayrollPermissions.PAYSLIP_SELF)
    public Documents.DownloadLink pdf(@PathVariable UUID id) {
        return self.pdf(id);
    }
}
