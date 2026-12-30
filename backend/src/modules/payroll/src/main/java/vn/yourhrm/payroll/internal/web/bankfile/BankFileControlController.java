package vn.yourhrm.payroll.internal.web.bankfile;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.bankfile.BankFileControlService;
import vn.yourhrm.payroll.internal.application.bankfile.BankFileControlService.ImportResult;
import vn.yourhrm.payroll.internal.application.bankfile.BankFileControlService.Reconciliation;
import vn.yourhrm.payroll.internal.infra.bankfile.BankFileControlStore;
import vn.yourhrm.payroll.internal.infra.bankfile.BankPaymentStore.FileRow;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Payment file control (BR-PAY-112): finance approval, the bank's status file import, the reconciliation and the
 * file's control trail. Account numbers are masked in every answer.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/bank-files/{id}")
class BankFileControlController {

    record ApproveRequest(Integer version) {
    }

    private final BankFileControlService service;

    BankFileControlController(BankFileControlService service) {
        this.service = service;
    }

    @PostMapping("/approve")
    @RequiresPermission(PayrollPermissions.BANKFILE_APPROVE)
    public FileRow approve(@PathVariable UUID id, @RequestBody(required = false) ApproveRequest request) {
        return service.approve(id, request == null ? null : request.version());
    }

    @PostMapping(value = "/status-imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(PayrollPermissions.BANKFILE_STATUS)
    public ImportResult importStatus(@PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        try {
            return service.importStatus(id, file.getOriginalFilename(), file.getBytes());
        } catch (IOException e) {
            throw ApiException.unprocessable("status-file-unreadable", "The status file could not be read");
        }
    }

    @GetMapping("/reconciliation")
    @RequiresPermission(PayrollPermissions.BANKFILE_STATUS)
    public Reconciliation reconciliation(@PathVariable UUID id) {
        return service.reconciliation(id);
    }

    @GetMapping("/status-imports/{importId}/rows")
    @RequiresPermission(PayrollPermissions.BANKFILE_STATUS)
    public List<BankFileControlStore.ImportRow> importRows(@PathVariable UUID id, @PathVariable UUID importId) {
        return service.importRows(id, importId);
    }
}
