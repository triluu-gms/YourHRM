package vn.yourhrm.payroll.internal.web.bankfile;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.bankfile.BankFileRenderer.RenderedFile;
import vn.yourhrm.payroll.internal.application.bankfile.BankFileTemplateService;
import vn.yourhrm.payroll.internal.application.bankfile.BankFileTemplateService.TemplateInput;
import vn.yourhrm.payroll.internal.application.bankfile.BankFileTemplateService.TemplateView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Bank file templates (US-PAY-099, BR-PAY-110): list (tenant and platform templates), create, add a version,
 * activate / deactivate and preview the file on sample data. Templates are tenant-wide configuration.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/bank-file-templates")
class BankFileTemplateController {

    private final BankFileTemplateService service;

    BankFileTemplateController(BankFileTemplateService service) {
        this.service = service;
    }

    record TemplateRequest(String code, String bankCode, String name, String fileFormat, String transferScope,
            String encoding, Map<String, Object> layout) {

        TemplateInput toInput() {
            return new TemplateInput(code, bankCode, name, fileFormat, transferScope, encoding, layout);
        }
    }

    record StatusRequest(String status, Integer version) {
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.BANKFILE_VIEW)
    public List<TemplateView> list(@RequestParam(required = false) String bankCode,
            @RequestParam(required = false) String status) {
        return service.list(bankCode, status);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.BANKFILE_VIEW)
    public TemplateView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping
    @RequiresPermission(value = PayrollPermissions.BANKFILE_UPDATE, tenantWide = true)
    public ResponseEntity<TemplateView> create(@RequestBody TemplateRequest req) {
        TemplateView v = service.create(req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/bank-file-templates/" + v.id())).body(v);
    }

    /** A new version of the template's code; omitted values are taken from {@code id}. */
    @PostMapping("/{id}/versions")
    @RequiresPermission(value = PayrollPermissions.BANKFILE_UPDATE, tenantWide = true)
    public ResponseEntity<TemplateView> newVersion(@PathVariable UUID id, @RequestBody TemplateRequest req) {
        TemplateView v = service.newVersion(id, req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/payroll/bank-file-templates/" + v.id())).body(v);
    }

    @PutMapping("/{id}/status")
    @RequiresPermission(value = PayrollPermissions.BANKFILE_UPDATE, tenantWide = true)
    public TemplateView status(@PathVariable UUID id, @RequestBody StatusRequest req) {
        return service.setStatus(id, req.status(), req.version());
    }

    /** The template rendered on sample data (fake accounts), as a download. */
    @PostMapping("/{id}/preview")
    @RequiresPermission(PayrollPermissions.BANKFILE_VIEW)
    public ResponseEntity<byte[]> preview(@PathVariable UUID id) {
        TemplateView t = service.get(id);
        RenderedFile f = service.preview(id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + t.code() + "-v"
                        + t.templateVersion() + "-sample." + f.extension() + "\"")
                .contentType(MediaType.parseMediaType(f.contentType())).body(f.content());
    }
}
