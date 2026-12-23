package vn.yourhrm.core.internal.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.ReorgService;
import vn.yourhrm.core.internal.application.ReorgService.ChangeRequest;
import vn.yourhrm.core.internal.application.ReorgService.CreateRequest;
import vn.yourhrm.core.internal.application.ReorgService.Impact;
import vn.yourhrm.core.internal.application.ReorgService.MappingCandidates;
import vn.yourhrm.core.internal.application.ReorgService.MappingRequest;
import vn.yourhrm.core.internal.application.ReorgService.PackageView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Reorganisation packages (P-02, BR-CORE-013..015; Dev1 core-p2). Reading needs {@code core.reorg.view}; drafting,
 * mapping, submitting and cancelling need {@code core.reorg.manage} on the package's legal entity; a retroactive
 * package also {@code core.reorg.backdate} (checked by the service).
 */
@RestController
@RequestMapping("/api/v1/core/reorg-packages")
class ReorgController {

    private final ReorgService reorgs;

    ReorgController(ReorgService reorgs) {
        this.reorgs = reorgs;
    }

    record PackageRequest(@NotBlank @Size(max = 40) String code, @NotBlank @Size(max = 200) String name,
            @Size(max = 2000) String description, @NotNull LocalDate effectiveDate, @NotNull UUID legalEntityId,
            Integer version) {

        CreateRequest toRequest() {
            return new CreateRequest(code, name, description, effectiveDate, legalEntityId);
        }
    }

    record ChangeBody(@NotBlank String changeType, UUID orgUnitId, UUID targetOrgUnitId, UUID newParentId,
            Map<String, Object> attributes) {
    }

    record MappingsBody(@NotNull List<@Valid MappingRequest> mappings) {
    }

    record SubmitBody(@Size(max = 2000) String retroReason, @NotNull Integer version) {
    }

    record CancelBody(@NotBlank @Size(max = 2000) String reason, @NotNull Integer version) {
    }

    @GetMapping
    @RequiresPermission(CorePermissions.REORG_VIEW)
    public List<PackageView> list(@RequestParam(name = "status", required = false) String status) {
        return reorgs.list(status);
    }

    @GetMapping("/{packageId}")
    @RequiresPermission(CorePermissions.REORG_VIEW)
    public PackageView get(@PathVariable UUID packageId) {
        return reorgs.get(packageId);
    }

    @PostMapping
    @RequiresPermission(CorePermissions.REORG_MANAGE)
    public ResponseEntity<PackageView> create(@Valid @RequestBody PackageRequest req) {
        PackageView created = reorgs.create(req.toRequest());
        return ResponseEntity.created(URI.create("/api/v1/core/reorg-packages/" + created.id())).body(created);
    }

    @PutMapping("/{packageId}")
    @RequiresPermission(CorePermissions.REORG_MANAGE)
    public PackageView update(@PathVariable UUID packageId, @Valid @RequestBody PackageRequest req) {
        return reorgs.update(packageId, req.toRequest(), req.version() == null ? -1 : req.version());
    }

    @PostMapping("/{packageId}/changes")
    @RequiresPermission(CorePermissions.REORG_MANAGE)
    public PackageView addChange(@PathVariable UUID packageId, @Valid @RequestBody ChangeBody body) {
        return reorgs.addChange(packageId, new ChangeRequest(body.changeType(), body.orgUnitId(),
                body.targetOrgUnitId(), body.newParentId(), body.attributes()));
    }

    @DeleteMapping("/{packageId}/changes/{changeId}")
    @RequiresPermission(CorePermissions.REORG_MANAGE)
    public PackageView removeChange(@PathVariable UUID packageId, @PathVariable UUID changeId) {
        return reorgs.removeChange(packageId, changeId);
    }

    /** BR-CORE-014: positions and employees of the merged / split / dissolved units, with their mapping. */
    @GetMapping("/{packageId}/mapping-candidates")
    @RequiresPermission(CorePermissions.REORG_VIEW)
    public List<MappingCandidates> mappingCandidates(@PathVariable UUID packageId) {
        return reorgs.mappingCandidates(packageId);
    }

    @PutMapping("/{packageId}/mappings")
    @RequiresPermission(CorePermissions.REORG_MANAGE)
    public PackageView saveMappings(@PathVariable UUID packageId, @Valid @RequestBody MappingsBody body) {
        return reorgs.saveMappings(packageId, body.mappings());
    }

    /** Maps everything unmapped to the single target of its merge / dissolve / one-way split. */
    @PostMapping("/{packageId}/mappings/auto")
    @RequiresPermission(CorePermissions.REORG_MANAGE)
    public PackageView autoMap(@PathVariable UUID packageId) {
        return reorgs.autoMap(packageId);
    }

    /** P-02 step 3: impact analysis and validation (dry run). */
    @PostMapping("/{packageId}/impact")
    @RequiresPermission(CorePermissions.REORG_VIEW)
    public Impact impact(@PathVariable UUID packageId) {
        return reorgs.impact(packageId);
    }

    @PostMapping("/{packageId}/submit")
    @RequiresPermission(CorePermissions.REORG_MANAGE)
    public PackageView submit(@PathVariable UUID packageId, @Valid @RequestBody SubmitBody body) {
        return reorgs.submit(packageId, body.retroReason(), body.version());
    }

    @PostMapping("/{packageId}/cancel")
    @RequiresPermission(CorePermissions.REORG_MANAGE)
    public PackageView cancel(@PathVariable UUID packageId, @Valid @RequestBody CancelBody body) {
        return reorgs.cancel(packageId, body.reason(), body.version());
    }

    /** Activates an approved package whose date has come (retry after a failed scheduled activation). */
    @PostMapping("/{packageId}/activate")
    @RequiresPermission(CorePermissions.REORG_MANAGE)
    public PackageView activate(@PathVariable UUID packageId) {
        return reorgs.activateNow(packageId);
    }
}
