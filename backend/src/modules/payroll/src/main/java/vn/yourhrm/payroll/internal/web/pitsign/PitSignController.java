package vn.yourhrm.payroll.internal.web.pitsign;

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
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService;
import vn.yourhrm.payroll.internal.application.pitsign.PitSignBatchService;
import vn.yourhrm.payroll.internal.application.pitsign.PitSignService;
import vn.yourhrm.payroll.internal.application.pitsign.PitSignService.CertificateSignView;
import vn.yourhrm.payroll.internal.application.pitsign.PitSignService.Overview;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Digital signature and transmission of PIT withholding certificates (BR-PAY-059 P2). */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/pit/sign")
class PitSignController {

    private final PitSignService service;
    private final PitSignBatchService batch;

    PitSignController(PitSignService service, PitSignBatchService batch) {
        this.service = service;
        this.batch = batch;
    }

    /** Refresh, sign and send the certificates of a legal entity and tax year in one action (BR-PAY-059, P2C). */
    @PostMapping("/batch")
    @RequiresPermission(PayrollPermissions.PIT_SIGN)
    public PitSignBatchService.BatchResult batch(@RequestBody PitSignBatchService.BatchRequest request) {
        return batch.run(request);
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public Overview overview(@RequestParam UUID legalEntityId) {
        return service.overview(legalEntityId);
    }

    @GetMapping("/certificates")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public List<PitCertificateService.CertificateView> certificates(@RequestParam UUID legalEntityId,
            @RequestParam(required = false) Integer taxYear) {
        return service.certificates(legalEntityId, taxYear);
    }

    @GetMapping("/certificates/{id}")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public CertificateSignView status(@PathVariable UUID id) {
        return service.status(id);
    }

    @PostMapping("/certificates/{id}")
    @RequiresPermission(PayrollPermissions.PIT_SIGN)
    public CertificateSignView sign(@PathVariable UUID id) {
        return service.sign(id);
    }

    @PostMapping("/certificates/{id}/transmit")
    @RequiresPermission(PayrollPermissions.PIT_SIGN)
    public CertificateSignView transmit(@PathVariable UUID id) {
        return service.transmit(id);
    }

    @PostMapping("/requests/{signId}/refresh")
    @RequiresPermission(PayrollPermissions.PIT_SIGN)
    public CertificateSignView refreshSign(@PathVariable UUID signId) {
        return service.refreshSign(signId);
    }

    @PostMapping("/requests/{signId}/cancel")
    @RequiresPermission(PayrollPermissions.PIT_SIGN)
    public CertificateSignView cancelSign(@PathVariable UUID signId) {
        return service.cancelSign(signId);
    }

    @PostMapping("/transmissions/{transmissionId}/refresh")
    @RequiresPermission(PayrollPermissions.PIT_SIGN)
    public CertificateSignView refreshTransmission(@PathVariable UUID transmissionId) {
        return service.refreshTransmission(transmissionId);
    }
}
