package vn.yourhrm.saas.internal.web.reporting;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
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
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.reporting.OutputFileCentre;
import vn.yourhrm.saas.internal.application.reporting.OutputFileCentre.Download;
import vn.yourhrm.saas.internal.application.reporting.OutputFileCentre.FileView;
import vn.yourhrm.saas.internal.application.reporting.OutputFileCentre.KindView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The output file centre (US-SAAS-052): bank payment files, GL journals, PIT XML returns and e-PIT certificates made
 * by the modules, in one list; download (step-up for bank files, statutory XML validated first; recorded and
 * audited) and the "uploaded to bank / eTax / accounting" mark with its date.
 */
@RestController
@RequestMapping("/api/v1/saas/output-files")
class OutputFileController {

    record UploadMark(@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate uploadedOn, String reference) {
    }

    private final OutputFileCentre centre;
    private final StepUpEvidence stepUp;

    OutputFileController(OutputFileCentre centre, StepUpEvidence stepUp) {
        this.centre = centre;
        this.stepUp = stepUp;
    }

    @GetMapping("/kinds")
    @RequiresPermission(SaasPermissions.OUTPUT_FILE_VIEW)
    public List<KindView> kinds() {
        return centre.kinds();
    }

    @GetMapping
    @RequiresPermission(SaasPermissions.OUTPUT_FILE_VIEW)
    public List<FileView> list(@RequestParam(name = "kind", required = false) List<String> kinds,
            @RequestParam(name = "legalEntityId", required = false) UUID legalEntityId,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "limit", required = false) Integer limit) {
        return centre.list(kinds, legalEntityId, from, to, limit);
    }

    /** The file's bytes, or 303 to a short-lived document link (files kept in the document service). */
    @GetMapping("/{kind}/{id}/content")
    @RequiresPermission(SaasPermissions.OUTPUT_FILE_VIEW)
    public ResponseEntity<byte[]> download(@PathVariable String kind, @PathVariable UUID id) {
        Download d = centre.download(kind, id, stepUp.current());
        if (d.content() == null) {
            return ResponseEntity.status(HttpStatus.SEE_OTHER).location(d.link()).build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(d.mediaType() == null ? "application/octet-stream"
                        : d.mediaType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(d.fileName())
                        .build().toString())
                .header("X-Content-SHA256", d.sha256())
                .body(d.content());
    }

    @PostMapping("/{kind}/{id}/uploaded")
    @RequiresPermission(SaasPermissions.OUTPUT_FILE_UPDATE)
    public FileView uploaded(@PathVariable String kind, @PathVariable UUID id, @RequestBody UploadMark body) {
        return centre.markUploaded(kind, id, body.uploadedOn(), body.reference());
    }
}
