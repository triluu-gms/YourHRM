package vn.yourhrm.recruitment.internal.privacy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.Documents.DownloadLink;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.privacy.CandidatePrivacyService.AffectedCandidate;
import vn.yourhrm.recruitment.internal.privacy.CandidatePrivacyService.Anonymised;
import vn.yourhrm.recruitment.internal.privacy.CandidatePrivacyService.Hold;
import vn.yourhrm.recruitment.internal.privacy.CandidatePrivacyService.Leftovers;
import vn.yourhrm.recruitment.internal.privacy.CandidatePrivacyService.RetentionResult;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Candidate privacy: consents, legal hold, anonymisation / retention, audited documents, breach list. */
@Entitled("module.rec")
@RestController("recPrivacyController")
@RequestMapping("/api/v1/recruitment")
class PrivacyController {

    private final CandidatePrivacyService privacy;
    private final CandidateConsents consents;
    private final PortalConsentService portalConsents;

    PrivacyController(CandidatePrivacyService privacy, CandidateConsents consents,
            PortalConsentService portalConsents) {
        this.privacy = privacy;
        this.consents = consents;
        this.portalConsents = portalConsents;
    }

    record LinkResponse(String link) {
    }

    /** A candidate-portal link of purpose PRIVACY: the candidate reviews and decides on their consents (P2C). */
    @PostMapping("/candidates/{candidateId}/privacy/portal-link")
    @RequiresPermission(RecruitmentPermissions.PRIVACY_UPDATE)
    public LinkResponse privacyLink(@PathVariable UUID candidateId) {
        return new LinkResponse(portalConsents.privacyLink(candidateId));
    }

    record HoldRequest(String reason, LocalDate reviewOn) {
    }

    record ReasonRequest(String reason) {
    }

    /** The registry's live answer per purpose (BR-REC-059); the cached status is a hint only. */
    @GetMapping("/candidates/{candidateId}/consents")
    @RequiresPermission(RecruitmentPermissions.PRIVACY_VIEW)
    @RecTransactional(readOnly = true)
    public Map<String, Boolean> consents(@PathVariable UUID candidateId) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        CandidateConsents.PURPOSES.forEach(p -> out.put(p, consents.hasConsent(candidateId, p)));
        return out;
    }

    @GetMapping("/legal-holds")
    @RequiresPermission(RecruitmentPermissions.PRIVACY_VIEW)
    public List<Hold> holds(@RequestParam(required = false) UUID candidateId,
            @RequestParam(defaultValue = "true") boolean activeOnly) {
        return privacy.holds(candidateId, activeOnly);
    }

    @PostMapping("/candidates/{candidateId}/legal-holds")
    @RequiresPermission(RecruitmentPermissions.LEGAL_HOLD_UPDATE)
    public Hold placeHold(@PathVariable UUID candidateId, @RequestBody HoldRequest r) {
        return privacy.placeHold(candidateId, r.reason(), r.reviewOn());
    }

    @PostMapping("/legal-holds/{holdId}/release")
    @RequiresPermission(RecruitmentPermissions.LEGAL_HOLD_UPDATE)
    public Hold release(@PathVariable UUID holdId, @RequestBody ReasonRequest r) {
        return privacy.releaseHold(holdId, r.reason());
    }

    @PostMapping("/candidates/{candidateId}/anonymise")
    @RequiresPermission(RecruitmentPermissions.PRIVACY_UPDATE)
    public Anonymised anonymise(@PathVariable UUID candidateId) {
        return privacy.anonymiseNow(candidateId);
    }

    /** D-rec-r2-dev2-05: Core documents and external calendar events the DPO still has to delete by hand. */
    @GetMapping("/candidates/{candidateId}/privacy/leftovers")
    @RequiresPermission(RecruitmentPermissions.PRIVACY_VIEW)
    public Leftovers leftovers(@PathVariable UUID candidateId) {
        return privacy.leftovers(candidateId);
    }

    /** Retention run (stand-in for the SaaS retention scheduler, D-rec-dev4-12); dry run by default. */
    @PostMapping("/privacy/retention/run")
    @RequiresPermission(RecruitmentPermissions.PRIVACY_UPDATE)
    public RetentionResult retention(@RequestParam(required = false) LocalDate asOf,
            @RequestParam(defaultValue = "true") boolean dryRun) {
        return privacy.runRetention(asOf, dryRun);
    }

    /** BR-REC-063: every CV / ID document view is audited. */
    @GetMapping("/candidates/{candidateId}/files/{fileId}/link")
    @RequiresPermission(RecruitmentPermissions.CANDIDATE_DOCUMENT_VIEW)
    public DownloadLink document(@PathVariable UUID candidateId, @PathVariable UUID fileId) {
        return privacy.documentLink(candidateId, fileId);
    }

    /** P15 / C-12: candidates affected by a breach window (DPO). */
    @GetMapping("/privacy/affected-candidates")
    @RequiresPermission(RecruitmentPermissions.PRIVACY_VIEW)
    public List<AffectedCandidate> affected(@RequestParam Instant createdBefore, @RequestParam Instant activeSince) {
        return privacy.affected(createdBefore, activeSince);
    }
}
