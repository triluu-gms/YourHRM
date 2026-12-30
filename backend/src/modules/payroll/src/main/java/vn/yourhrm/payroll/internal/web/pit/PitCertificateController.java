package vn.yourhrm.payroll.internal.web.pit;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService;
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService.CancelRequest;
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService.CertificateView;
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService.IssueRequest;
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService.SeriesRequest;
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService.SeriesView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * PIT withholding certificates (US-PAY-082): number series per legal entity × symbol, issue (blocked on an invalid tax
 * code), cancel / replace, data XML, UNSIGNED PDF through Core's document service.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/pit")
class PitCertificateController {

    private final PitCertificateService certificates;

    PitCertificateController(PitCertificateService certificates) {
        this.certificates = certificates;
    }

    @PostMapping("/certificate-series")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public SeriesView createSeries(@RequestBody SeriesRequest r) {
        return certificates.createSeries(r);
    }

    @GetMapping("/certificate-series")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public List<SeriesView> series(@RequestParam UUID legalEntityId) {
        return certificates.seriesOf(legalEntityId);
    }

    @PostMapping("/certificate-series/{id}/close")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public SeriesView closeSeries(@PathVariable UUID id) {
        return certificates.closeSeries(id);
    }

    @PostMapping("/certificates")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public CertificateView issue(@RequestBody IssueRequest r) {
        return certificates.issue(r);
    }

    @GetMapping("/certificates")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public List<CertificateView> list(@RequestParam UUID legalEntityId, @RequestParam(required = false) Integer taxYear,
            @RequestParam(required = false) UUID employmentId, @RequestParam(required = false) UUID casualPayeeId) {
        return certificates.list(legalEntityId, taxYear, employmentId, casualPayeeId);
    }

    @GetMapping("/certificates/{id}")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public CertificateView get(@PathVariable UUID id) {
        return certificates.get(id);
    }

    @PostMapping("/certificates/{id}/cancel")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public CertificateView cancel(@PathVariable UUID id, @RequestBody(required = false) CancelRequest r) {
        return certificates.cancel(id, r);
    }

    @GetMapping("/certificates/{id}/xml")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public ResponseEntity<byte[]> xml(@PathVariable UUID id) {
        PitCertificateService.Xml x = certificates.xml(id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_XML)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + x.fileName() + "\"")
                .body(x.xml());
    }

    /** Generates (or regenerates) the UNSIGNED PDF from the tenant's certificate template. */
    @PostMapping("/certificates/{id}/pdf")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public CertificateView generatePdf(@PathVariable UUID id) {
        return certificates.pdf(id);
    }

    @GetMapping("/certificates/{id}/pdf")
    @RequiresPermission(PayrollPermissions.PIT_DECLARATION)
    public Documents.DownloadLink pdf(@PathVariable UUID id) {
        return certificates.pdfLink(id);
    }
}
