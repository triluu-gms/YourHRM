package vn.yourhrm.recruitment.internal.hire;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.recruitment.internal.candidate.CandidateFileService;
import vn.yourhrm.recruitment.internal.candidate.CandidateFileService.StoredFile;
import vn.yourhrm.recruitment.internal.hire.PortalTokens.Verified;
import vn.yourhrm.recruitment.internal.hire.PreboardingService.ChecklistView;
import vn.yourhrm.recruitment.internal.hire.PreboardingService.ScanSlot;
import vn.yourhrm.recruitment.internal.hire.PreboardingService.ScanView;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The candidate uploads the scans of pre-boarding items through the portal (D-rec-dev4-03, BR-REC-048, C-02 scans
 * only). Checks, in this order: the link / session ({@link PortalTokens#verify(String, String)}, audited as
 * {@code UPLOAD_SCAN}), a PREBOARDING link, an open checklist, an item that takes scans and is not verified / waived,
 * the item's limits (number of files, size, PDF / JPEG / PNG). The file is then stored through Core's
 * {@code Documents.trustedUpload} as {@code REC_CANDIDATE_SENSITIVE} owned by the candidate
 * ({@link CandidateFileService#attachPortalScan}: Core validates the content and queues the antivirus scan), linked to
 * the item, and the item becomes SUBMITTED. HR still verifies it, and only once every scan is CLEAN.
 */
@Service
public class PortalScanService {

    /** What the candidate gets back: the next session, the item and its scans with the limits. */
    public record PortalScanView(String session, String itemCode, String itemStatus, int maxFiles, long maxBytes,
            List<String> mediaTypes, List<PortalScan> scans) {
    }

    /** A scan as the candidate sees it. */
    public record PortalScan(String fileName, String mediaType, Long sizeBytes, String scanStatus) {
    }

    private final PortalTenantBinding binding;
    private final PortalTokens tokens;
    private final PreboardingService preboarding;
    private final CandidateFileService files;
    private final AuditLog audit;
    private PortalScanService self;

    public PortalScanService(PortalTenantBinding binding, PortalTokens tokens, PreboardingService preboarding,
            CandidateFileService files, AuditLog audit) {
        this.binding = binding;
        this.tokens = tokens;
        this.preboarding = preboarding;
        this.files = files;
        this.audit = audit;
    }

    @Autowired
    void setSelf(@Lazy PortalScanService self) {
        this.self = self;
    }

    /** Uploads a scan of the candidate's item. */
    public PortalScanView upload(String token, String itemCode, String fileName, String mediaType, byte[] content) {
        return binding.call(token, () -> self.uploadInTenant(token, itemCode, fileName, mediaType, content));
    }

    @RecTransactional
    public PortalScanView uploadInTenant(String token, String itemCode, String fileName, String mediaType,
            byte[] content) {
        Verified v = tokens.verify(token, "UPLOAD_SCAN");
        if (!"PREBOARDING".equals(v.link().purpose())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "portal-purpose", "This link does not open pre-boarding");
        }
        ChecklistView checklist = preboarding.checklistUnchecked(v.link().applicationId());
        if (!List.of("IN_PROGRESS", "READY").contains(checklist.preboardingStatus())) {
            throw ApiException.conflict("checklist-not-open", "The pre-boarding checklist is closed");
        }
        ScanSlot slot = preboarding.scanSlot(v.link().applicationId(), itemCode);
        String media = mediaType == null ? "" : mediaType.toLowerCase(Locale.ROOT).strip();
        if (content == null || content.length == 0) {
            throw ApiException.unprocessable("empty-file", "The file is empty");
        }
        if (content.length > slot.limits().maxBytes()) {
            throw ApiException.unprocessable("file-too-large", "The scan exceeds " + slot.limits().maxBytes()
                    + " bytes", Map.of("limitBytes", slot.limits().maxBytes()));
        }
        if (!slot.limits().mediaTypes().contains(media)) {
            throw ApiException.unprocessable("media-type-not-allowed", "A scan of " + itemCode + " is "
                    + String.join(", ", slot.limits().mediaTypes()), Map.of("allowed", slot.limits().mediaTypes()));
        }
        StoredFile stored = files.attachPortalScan(slot.candidateId(),
                PreboardingRules.scanFileType(itemCode, slot.valueKind()), fileName, media, content);
        ChecklistView after = preboarding.linkScan(slot, stored.fileId(), stored.documentId(), "PORTAL");
        audit.record(new BusinessAction("UPLOAD", "rec", "preboarding_item", slot.itemId(), null,
                Map.of("channel", "candidate-portal", "itemType", itemCode, "documentId",
                        stored.documentId().toString(), "applicationId", slot.applicationId().toString())));
        String status = after.items().stream().filter(i -> i.itemTypeCode().equals(itemCode)).findFirst()
                .map(PreboardingService.ItemView::status).orElse(null);
        List<PortalScan> scans = preboarding.scans(slot.itemId()).stream().map(PortalScanService::portal).toList();
        return new PortalScanView(v.session(), itemCode, status, slot.limits().maxFiles(), slot.limits().maxBytes(),
                slot.limits().mediaTypes(), scans);
    }

    private static PortalScan portal(ScanView s) {
        return new PortalScan(s.fileName(), s.mediaType(), s.sizeBytes(), s.scanStatus());
    }
}
