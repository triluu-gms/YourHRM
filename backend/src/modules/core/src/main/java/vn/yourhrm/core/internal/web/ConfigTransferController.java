package vn.yourhrm.core.internal.web;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.ConfigTransferService;
import vn.yourhrm.core.internal.application.ConfigTransferService.ImportResult;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Export / import of the tenant configuration between environments (NFR-CORE-013). */
@RestController
@RequestMapping("/api/v1/core/config-transfer")
class ConfigTransferController {

    private final ConfigTransferService transfers;

    ConfigTransferController(ConfigTransferService transfers) {
        this.transfers = transfers;
    }

    @GetMapping("/sections")
    @RequiresPermission(value = CorePermissions.CONFIG_EXPORT, tenantWide = true)
    public List<String> sections() {
        return ConfigTransferService.SECTIONS;
    }

    /** POST because every export is recorded; the bundle is returned as a JSON download. */
    @PostMapping("/export")
    @RequiresPermission(value = CorePermissions.CONFIG_EXPORT, tenantWide = true)
    public ResponseEntity<Map<String, Object>> export(@RequestParam(required = false) List<String> sections,
            @RequestParam(required = false) String sourceEnv) {
        Map<String, Object> bundle = transfers.export(sections, sourceEnv);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"yourhrm-core-config.json\"")
                .body(bundle);
    }

    /** Dry run unless {@code dryRun=false}. */
    @PostMapping("/import")
    @RequiresPermission(value = CorePermissions.CONFIG_IMPORT, tenantWide = true)
    public ImportResult importBundle(@RequestBody Map<String, Object> bundle,
            @RequestParam(defaultValue = "true") boolean dryRun,
            @RequestParam(required = false) List<String> sections) {
        return transfers.importBundle(bundle, dryRun, sections);
    }

    @GetMapping("/history")
    @RequiresPermission(value = CorePermissions.CONFIG_EXPORT, tenantWide = true)
    public List<Map<String, Object>> history() {
        return transfers.history();
    }
}
