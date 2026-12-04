package vn.yourhrm.payroll.internal.web.payslip;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.PayslipJobs.Summary;
import vn.yourhrm.payroll.internal.application.payslip.PayslipDelivery;
import vn.yourhrm.payroll.internal.application.payslip.PayslipDelivery.DeliveryView;
import vn.yourhrm.payroll.internal.application.payslip.PayslipPublisher;
import vn.yourhrm.payroll.internal.application.payslip.PayslipService;
import vn.yourhrm.payroll.internal.application.payslip.PayslipService.IssueSummary;
import vn.yourhrm.payroll.internal.application.payslip.PayslipService.PayslipView;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Payslips of approved runs for C&amp;B (US-PAY-093/094): list per run, content, PDF link, (re)issue and render the
 * missing PDFs, publish the due payslips. Scoped by the run's legal entity; anything else is not found.
 */
@RestController
@RequestMapping("/api/v1/payroll/payslips")
class PayslipController {

    private final PayslipService payslips;
    private final PayslipPublisher publisher;
    private final PayslipDelivery delivery;
    private final BusinessClock clock;

    PayslipController(PayslipService payslips, PayslipPublisher publisher, PayslipDelivery delivery,
            BusinessClock clock) {
        this.payslips = payslips;
        this.publisher = publisher;
        this.delivery = delivery;
        this.clock = clock;
    }

    /** The e-mail attempts (and prints) of a payslip with their status (US-PAY-096); no address, no password. */
    @GetMapping("/{id}/deliveries")
    @RequiresPermission(PayrollPermissions.PAYSLIP_VIEW)
    public List<DeliveryView> deliveries(@PathVariable UUID id) {
        return delivery.deliveries(id);
    }

    /** Sends a published payslip again (a new attempt, audited). */
    @PostMapping("/{id}/resend")
    @RequiresPermission(PayrollPermissions.PAYSLIP_SEND)
    public DeliveryView resend(@PathVariable UUID id) {
        return delivery.resend(id);
    }

    /**
     * Publishes the payslips that are due (US-PAY-094) until the platform job scheduler runs {@code PayslipJobs};
     * {@code at} defaults to now. Needs {@code pay.payslip.send} tenant-wide.
     */
    @PostMapping("/publish-due")
    @RequiresPermission(PayrollPermissions.PAYSLIP_SEND)
    public Summary publishDue(@RequestParam(required = false) Instant at) {
        return publisher.publishInScope(at == null ? clock.now() : at);
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.PAYSLIP_VIEW)
    public List<PayslipView> list(@RequestParam UUID runId) {
        return payslips.list(runId);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.PAYSLIP_VIEW)
    public PayslipView get(@PathVariable UUID id) {
        return payslips.get(id);
    }

    @GetMapping("/{id}/pdf")
    @RequiresPermission(PayrollPermissions.PAYSLIP_VIEW)
    public Documents.DownloadLink pdf(@PathVariable UUID id) {
        return payslips.pdfLink(id);
    }

    @PostMapping("/runs/{runId}/issue")
    @RequiresPermission(PayrollPermissions.PAYSLIP_SEND)
    public IssueSummary issue(@PathVariable UUID runId) {
        return payslips.issue(runId);
    }
}
