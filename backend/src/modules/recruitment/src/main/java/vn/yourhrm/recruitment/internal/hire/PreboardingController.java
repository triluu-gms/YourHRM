package vn.yourhrm.recruitment.internal.hire;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.hire.PreboardingRules.ItemType;
import vn.yourhrm.recruitment.internal.hire.PreboardingRules.ScanLimits;
import vn.yourhrm.recruitment.internal.hire.PreboardingService.ScanView;
import vn.yourhrm.recruitment.internal.hire.PreboardingService.ChecklistView;
import vn.yourhrm.recruitment.internal.hire.PreboardingService.ItemTypeView;
import vn.yourhrm.recruitment.internal.hire.PreboardingService.ItemValue;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Pre-boarding checklist configuration and HR verification (BR-REC-048/049). */
@Entitled(CandidatePortalService.MODULE)
@RestController
@RequestMapping("/api/v1/recruitment")
class PreboardingController {

    private final PreboardingService preboarding;

    PreboardingController(PreboardingService preboarding) {
        this.preboarding = preboarding;
    }

    record ItemTypeRequest(@NotBlank String nameVi, String nameEn, @NotBlank String valueKind,
            @NotBlank String handoffGroup, Boolean requiresDocument, Boolean mandatory, Boolean sensitive,
            Boolean enabled, String legalBasisNote, Integer sortOrder, Integer scanMaxFiles, Long scanMaxBytes,
            List<String> scanMediaTypes) {

        /** The scan limits to store: null when none is given; a missing one keeps the current (or default) value. */
        ScanLimits limits(ItemTypeView current) {
            if (scanMaxFiles == null && scanMaxBytes == null && scanMediaTypes == null) {
                return null;
            }
            ScanLimits base = current == null ? PreboardingRules.DEFAULT_SCAN_LIMITS
                    : new ScanLimits(current.scanMaxFiles(), current.scanMaxBytes(), current.scanMediaTypes());
            return new ScanLimits(scanMaxFiles == null ? base.maxFiles() : scanMaxFiles,
                    scanMaxBytes == null ? base.maxBytes() : scanMaxBytes,
                    scanMediaTypes == null ? base.mediaTypes() : scanMediaTypes);
        }
    }

    record ValueRequest(String value, Map<String, String> details, UUID documentId) {
    }

    record ReasonRequest(String reason) {
    }

    record LinkResponse(String link) {
    }

    @GetMapping("/preboarding-item-types")
    @RequiresPermission(RecruitmentPermissions.PREBOARDING_VIEW)
    public List<ItemTypeView> types() {
        return preboarding.types();
    }

    @PutMapping("/preboarding-item-types/{code}")
    @RequiresPermission(RecruitmentPermissions.PREBOARDING_CONFIG)
    public ItemTypeView saveType(@PathVariable String code, @Valid @RequestBody ItemTypeRequest r) {
        ItemType t = new ItemType(code, r.nameVi(), r.nameEn(), r.valueKind(), r.handoffGroup(),
                Boolean.TRUE.equals(r.requiresDocument()), !Boolean.FALSE.equals(r.mandatory()),
                Boolean.TRUE.equals(r.sensitive()), !Boolean.FALSE.equals(r.enabled()), r.legalBasisNote(),
                r.sortOrder() == null ? 100 : r.sortOrder());
        ItemTypeView current = r.scanMaxFiles() == null && r.scanMaxBytes() == null && r.scanMediaTypes() == null
                ? null : preboarding.types().stream().filter(v -> v.code().equals(code)).findFirst().orElse(null);
        return preboarding.saveType(t, r.limits(current));
    }

    /** The current scans of an item (D-rec-dev4-03); a scan opens through the candidate files (audited). */
    @GetMapping("/applications/{applicationId}/preboarding/items/{itemCode}/scans")
    @RequiresPermission(RecruitmentPermissions.PREBOARDING_VIEW)
    public List<ScanView> scans(@PathVariable UUID applicationId, @PathVariable String itemCode) {
        return preboarding.scans(applicationId, itemCode);
    }

    @PostMapping("/applications/{applicationId}/preboarding/open")
    @RequiresPermission(RecruitmentPermissions.PREBOARDING_VERIFY)
    public ChecklistView open(@PathVariable UUID applicationId) {
        return preboarding.open(applicationId);
    }

    @GetMapping("/applications/{applicationId}/preboarding")
    @RequiresPermission(RecruitmentPermissions.PREBOARDING_VIEW)
    public ChecklistView checklist(@PathVariable UUID applicationId) {
        return preboarding.checklist(applicationId);
    }

    /** A magic link for the candidate portal (valid 7 days, 30 min idle sessions); the recruiter sends it. */
    @PostMapping("/applications/{applicationId}/preboarding/portal-link")
    @RequiresPermission(RecruitmentPermissions.PREBOARDING_VERIFY)
    public LinkResponse portalLink(@PathVariable UUID applicationId) {
        return new LinkResponse(preboarding.portalLink(applicationId));
    }

    @PutMapping("/applications/{applicationId}/preboarding/items/{itemCode}")
    @RequiresPermission(RecruitmentPermissions.PREBOARDING_VERIFY)
    public ChecklistView submit(@PathVariable UUID applicationId, @PathVariable String itemCode,
            @RequestBody ValueRequest r) {
        return preboarding.submitByHr(applicationId, itemCode, r.value(), r.details(), r.documentId());
    }

    @PostMapping("/preboarding-items/{itemId}/verify")
    @RequiresPermission(RecruitmentPermissions.PREBOARDING_VERIFY)
    public ChecklistView verify(@PathVariable UUID itemId) {
        return preboarding.verify(itemId);
    }

    @PostMapping("/preboarding-items/{itemId}/reject")
    @RequiresPermission(RecruitmentPermissions.PREBOARDING_VERIFY)
    public ChecklistView reject(@PathVariable UUID itemId, @RequestBody ReasonRequest r) {
        return preboarding.reject(itemId, r.reason());
    }

    @PostMapping("/preboarding-items/{itemId}/waive")
    @RequiresPermission(RecruitmentPermissions.PREBOARDING_VERIFY)
    public ChecklistView waive(@PathVariable UUID itemId, @RequestBody ReasonRequest r) {
        return preboarding.waive(itemId, r.reason());
    }

    /** The unmasked value (audited). */
    @GetMapping("/preboarding-items/{itemId}/value")
    @RequiresPermission(RecruitmentPermissions.PREBOARDING_VIEW_SENSITIVE)
    public ItemValue reveal(@PathVariable UUID itemId) {
        return preboarding.reveal(itemId);
    }
}
