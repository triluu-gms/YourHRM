package vn.yourhrm.payroll.internal.web.gl;

import java.time.LocalDate;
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
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.gl.GlExportService;
import vn.yourhrm.payroll.internal.application.gl.GlExportService.Export;
import vn.yourhrm.payroll.internal.application.gl.GlExportService.JournalDetail;
import vn.yourhrm.payroll.internal.application.gl.GlExportService.JournalView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** GL journal of an approved run and its CSV / Excel export (US-PAY-102). */
@Entitled(value = "module.pay", legalEntityOf = "pay.run", recordParam = "runId")
@RestController
@RequestMapping("/api/v1/payroll")
class GlJournalController {

    record GenerateRequest(LocalDate postingDate) {
    }

    private final GlExportService service;

    GlJournalController(GlExportService service) {
        this.service = service;
    }

    @PostMapping("/runs/{runId}/gl-journals")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PayrollPermissions.GL_EXPORT)
    public JournalDetail generate(@PathVariable UUID runId, @RequestBody(required = false) GenerateRequest request) {
        return service.generate(runId, request == null ? null : request.postingDate());
    }

    @GetMapping("/runs/{runId}/gl-journals")
    @RequiresPermission(PayrollPermissions.GL_EXPORT)
    public List<JournalView> list(@PathVariable UUID runId) {
        return service.journals(runId);
    }

    @GetMapping("/gl-journals/{id}")
    @RequiresPermission(PayrollPermissions.GL_EXPORT)
    public JournalDetail get(@PathVariable UUID id) {
        return service.journal(id);
    }

    @GetMapping("/gl-journals/{id}/file")
    @RequiresPermission(PayrollPermissions.GL_EXPORT)
    public ResponseEntity<byte[]> file(@PathVariable UUID id,
            @RequestParam(required = false, defaultValue = "CSV") String format,
            @RequestParam(required = false) String lang) {
        Export e = service.export(id, format, lang);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + e.fileName() + "\"")
                .contentType(MediaType.parseMediaType(e.contentType())).body(e.content());
    }
}
