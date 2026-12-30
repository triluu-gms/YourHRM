package vn.yourhrm.payroll.internal.web.payslip;

import jakarta.servlet.http.HttpServletRequest;
import vn.yourhrm.shared.auth.api.AllowedWhileSuspended;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.payslip.PayslipPasswordService;
import vn.yourhrm.payroll.internal.application.payslip.PayslipPasswordService.PreferenceView;
import vn.yourhrm.payroll.internal.application.payslip.PayslipSelfService;
import vn.yourhrm.payroll.internal.application.payslip.PayslipService.PayslipView;
import vn.yourhrm.payroll.internal.web.EssStepUp;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The employee's own payslips on ESS (US-PAY-094): history, content and PDF; and their payslip password and delivery
 * channel (US-PAY-095; setting and resetting the password need a step-up). SELF scope on the employment; anyone else's
 * is not found. The password is write-only: no endpoint returns it. Opening the payslips (list, content, PDF) may need
 * a fresh step-up ({@link PayslipViewStepUp}, BR-SAAS-077 on the PWA); every answer is {@code no-store}
 * ({@link PayslipNoStoreFilter}).
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/payslips/ess")
@AllowedWhileSuspended(reason = "the employee's own payslip (US-SAAS-002 allow-list)")
class PayslipSelfController {

    /** The new password; never logged ({@link #toString} hides it). */
    public record PasswordRequest(UUID employmentId, String password) {

        @Override
        public String toString() {
            return "PasswordRequest[employmentId=" + employmentId + ", password=***]";
        }
    }

    public record ChannelRequest(UUID employmentId, String channel) {
    }

    private final PayslipSelfService self;
    private final PayslipPasswordService passwords;
    private final EssStepUp stepUp;
    private final PayslipViewStepUp viewStepUp;

    PayslipSelfController(PayslipSelfService self, PayslipPasswordService passwords, EssStepUp stepUp,
            PayslipViewStepUp viewStepUp) {
        this.self = self;
        this.passwords = passwords;
        this.stepUp = stepUp;
        this.viewStepUp = viewStepUp;
    }

    @GetMapping("/preference")
    @RequiresPermission(PayrollPermissions.PAYSLIP_SELF)
    public PreferenceView preference(@RequestParam UUID employmentId) {
        return passwords.view(employmentId);
    }

    @PutMapping("/password")
    @RequiresPermission(PayrollPermissions.PAYSLIP_SELF)
    public PreferenceView setPassword(@RequestBody PasswordRequest req) {
        String evidence = stepUp.require();
        return passwords.set(req.employmentId(), req.password(), evidence);
    }

    @DeleteMapping("/password")
    @RequiresPermission(PayrollPermissions.PAYSLIP_SELF)
    public PreferenceView resetPassword(@RequestParam UUID employmentId) {
        String evidence = stepUp.require();
        return passwords.reset(employmentId, evidence);
    }

    @PutMapping("/preference")
    @RequiresPermission(PayrollPermissions.PAYSLIP_SELF)
    public PreferenceView channel(@RequestBody ChannelRequest req) {
        return passwords.channel(req.employmentId(), req.channel());
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.PAYSLIP_SELF)
    public List<PayslipView> list(@RequestParam UUID employmentId, HttpServletRequest request) {
        viewStepUp.require(request);
        return self.list(employmentId);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.PAYSLIP_SELF)
    public PayslipView get(@PathVariable UUID id, HttpServletRequest request) {
        viewStepUp.require(request);
        return self.get(id);
    }

    @GetMapping("/{id}/pdf")
    @RequiresPermission(PayrollPermissions.PAYSLIP_SELF)
    public Documents.DownloadLink pdf(@PathVariable UUID id, HttpServletRequest request) {
        viewStepUp.require(request);
        return self.pdf(id);
    }
}
