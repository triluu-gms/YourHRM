package vn.yourhrm.saas.internal.web.legal;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.legal.LegalProvenanceService;
import vn.yourhrm.saas.internal.application.legal.LegalProvenanceService.KeyHistory;
import vn.yourhrm.saas.internal.application.legal.LegalProvenanceService.Provenance;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Which values a stamped result used (US-SAAS-037) and the history of one key (US-SAAS-035), for tenant users who may
 * see legal parameters. {@code format=csv} exports the provenance for an audit file.
 */
@RestController
@RequestMapping("/api/v1/saas/legal-parameters")
class LegalProvenanceController {

    private final LegalProvenanceService provenance;

    LegalProvenanceController(LegalProvenanceService provenance) {
        this.provenance = provenance;
    }

    @GetMapping("/provenance")
    @RequiresPermission(SaasPermissions.LEGAL_PARAM_VIEW)
    public ResponseEntity<?> provenance(@RequestParam long packVersion,
            @RequestParam(required = false) Integer overrideVersion,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(required = false) UUID legalEntityId, @RequestParam(required = false) UUID locationId,
            @RequestParam(required = false) List<String> keys, @RequestParam(required = false) String format) {
        Provenance p = provenance.provenance(packVersion, overrideVersion, asOf, legalEntityId, locationId, keys);
        if ("csv".equalsIgnoreCase(format)) {
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"legal-parameters-pack"
                            + packVersion + "-" + asOf + ".csv\"")
                    .contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
                    .body(LegalProvenanceService.csv(p));
        }
        return ResponseEntity.ok(p);
    }

    @GetMapping("/keys/{key}/history")
    @RequiresPermission(SaasPermissions.LEGAL_PARAM_VIEW)
    public KeyHistory history(@PathVariable String key) {
        return provenance.history(key);
    }
}
