package vn.yourhrm.recruitment.internal.hire;

import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import vn.yourhrm.recruitment.internal.hire.PortalScanService.PortalScanView;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * Scan upload of the candidate portal (D-rec-dev4-03). Multipart: the signed link / session is the form field
 * {@code token} (in the body, never in a header or the URL), the scan is {@code file}.
 */
@Baseline("candidate portal: no tenant user; the link binds the tenant and the service checks module.rec")
@RestController
@RequestMapping("/api/v1/recruitment/portal")
class CandidatePortalUploadController {

    private final PortalScanService scans;

    CandidatePortalUploadController(PortalScanService scans) {
        this.scans = scans;
    }

    @PostMapping(path = "/preboarding/items/{itemCode}/scans", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PublicEndpoint(reason = "candidate magic link: the signed link / session in the body authenticates the call")
    public ResponseEntity<PortalScanView> upload(@PathVariable String itemCode, @RequestParam("token") String token,
            @RequestParam("file") MultipartFile file) throws IOException {
        return ResponseEntity.status(HttpStatus.CREATED).body(scans.upload(token, itemCode,
                file.getOriginalFilename(), file.getContentType(), file.getBytes()));
    }
}
