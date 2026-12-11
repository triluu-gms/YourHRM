package vn.yourhrm.payroll.internal.web.bankfile;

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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.bankfile.BankPaymentFileService;
import vn.yourhrm.payroll.internal.application.bankfile.BankPaymentFileService.Download;
import vn.yourhrm.payroll.internal.application.bankfile.BankPaymentFileService.FileDetail;
import vn.yourhrm.payroll.internal.application.bankfile.BankPaymentFileService.FileView;
import vn.yourhrm.payroll.internal.application.bankfile.BankPaymentFileService.GenerateRequest;
import vn.yourhrm.payroll.internal.application.bankfile.BankPaymentFileService.Generation;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Bank payment files of an approved run (US-PAY-100): generate per payer account, list, see (masked account
 * numbers), download (audited) and mark sent.
 */
@Entitled(value = "module.pay", legalEntityOf = "pay.run", recordParam = "runId")
@RestController
@RequestMapping("/api/v1/payroll")
class BankPaymentFileController {

    record SentRequest(Integer version) {
    }

    private final BankPaymentFileService service;

    BankPaymentFileController(BankPaymentFileService service) {
        this.service = service;
    }

    @PostMapping("/runs/{runId}/bank-files")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.BANKFILE_GENERATE)
    public Generation generate(@PathVariable UUID runId, @RequestBody(required = false) GenerateRequest request) {
        return service.generate(runId, request);
    }

    @GetMapping("/runs/{runId}/bank-files")
    @RequiresPermission(PayrollPermissions.BANKFILE_GENERATE)
    public List<FileView> list(@PathVariable UUID runId) {
        return service.files(runId);
    }

    @GetMapping("/bank-files/{id}")
    @RequiresPermission(PayrollPermissions.BANKFILE_GENERATE)
    public FileDetail get(@PathVariable UUID id) {
        return service.file(id);
    }

    @GetMapping("/bank-files/{id}/content")
    @RequiresPermission(PayrollPermissions.BANKFILE_GENERATE)
    public ResponseEntity<byte[]> content(@PathVariable UUID id) {
        Download d = service.download(id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + d.fileName() + "\"")
                .contentType(MediaType.parseMediaType(d.contentType())).body(d.content());
    }

    @PostMapping("/bank-files/{id}/sent")
    @RequiresPermission(PayrollPermissions.RUN_PAY)
    public FileView sent(@PathVariable UUID id, @RequestBody(required = false) SentRequest request) {
        return service.markSent(id, request == null ? null : request.version());
    }
}
