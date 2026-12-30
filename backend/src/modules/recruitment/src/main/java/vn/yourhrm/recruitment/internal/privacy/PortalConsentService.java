package vn.yourhrm.recruitment.internal.privacy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.recruitment.internal.hire.PortalTenantBinding;
import vn.yourhrm.recruitment.internal.hire.PortalTokens;
import vn.yourhrm.recruitment.internal.hire.PortalTokens.Verified;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.privacy.ConsentRegistry;
import vn.yourhrm.shared.common.privacy.ConsentRegistry.Notice;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The candidate manages their own consents in the candidate portal (BR-REC-059, BR-REC-024, C-09; P2C): every link
 * of the candidate (PRIVACY, PREBOARDING, INTERVIEW, OFFER) shows the notices in effect with the registry's live
 * answer and lets the candidate give or withdraw the talent-pool consent; the application-processing consent can be
 * withdrawn (a withdrawal does not undo processing done before it). HR sends a PRIVACY link from the candidate's
 * privacy page; it does not need an open application.
 */
@Service
public class PortalConsentService {

    static final Duration PRIVACY_LINK_VALIDITY = Duration.ofDays(7);

    /** A purpose as the candidate sees it: the notice in effect (null = none published) and the registry's answer. */
    public record PortalConsent(String purpose, Integer noticeVersion, String titleVi, String titleEn, String bodyVi,
            String bodyEn, boolean consented) {
    }

    public record PortalConsents(String session, List<PortalConsent> consents) {
    }

    private final PortalTokens tokens;
    private final PortalTenantBinding binding;
    private final CandidateConsentCapture capture;
    private final CandidateConsents consents;
    private final RecDb db;
    private final AuditLog audit;
    private PortalConsentService self;

    PortalConsentService(PortalTokens tokens, PortalTenantBinding binding, CandidateConsentCapture capture,
            CandidateConsents consents, RecDb db, AuditLog audit) {
        this.tokens = tokens;
        this.binding = binding;
        this.capture = capture;
        this.consents = consents;
        this.db = db;
        this.audit = audit;
    }

    @Autowired
    void setSelf(@Lazy PortalConsentService self) {
        this.self = self;
    }

    public PortalConsents list(String token) {
        return binding.call(token, () -> self.listInTenant(token));
    }

    public PortalConsents decide(String token, String purpose, boolean consent, Integer noticeVersion) {
        return binding.call(token, () -> self.decideInTenant(token, purpose, consent, noticeVersion));
    }

    @RecTransactional
    public PortalConsents listInTenant(String token) {
        Verified v = tokens.verify(token, "CONSENTS");
        return view(v);
    }

    @RecTransactional
    public PortalConsents decideInTenant(String token, String purpose, boolean consent, Integer noticeVersion) {
        Verified v = tokens.verify(token, "CONSENT_" + (consent ? "GIVE" : "WITHDRAW"));
        if (!CandidateConsentCapture.SELF_SERVICE.contains(purpose)) {
            throw ApiException.unprocessable("purpose-not-self-service",
                    "The candidate decides on " + CandidateConsentCapture.SELF_SERVICE + " only");
        }
        UUID candidate = v.link().candidateId();
        requireActive(candidate);
        if (consent) {
            if ("APPLICATION_PROCESSING".equals(purpose)) {
                throw ApiException.unprocessable("purpose-given-on-apply",
                        "Consent to processing the application is given when applying");
            }
            if (noticeVersion == null || !capture.give(candidate, purpose, String.valueOf(noticeVersion),
                    ConsentRegistry.CANDIDATE_PORTAL)) {
                throw ApiException.unprocessable("consent-not-recorded", "The consent could not be recorded: "
                        + "the notice shown is not the one in effect, or none is published");
            }
        } else if (!capture.withdraw(candidate, purpose, ConsentRegistry.CANDIDATE_PORTAL)) {
            throw ApiException.notFound("Consent", purpose);
        }
        audit.record(new BusinessAction(consent ? "CONSENT_GIVEN" : "CONSENT_WITHDRAWN", "rec", "candidate",
                candidate, null, Map.of("purpose", purpose, "channel", "CANDIDATE_PORTAL")));
        return view(v);
    }

    /** A PRIVACY link of the candidate (no application needed); HR sends it. */
    @RecTransactional
    public String privacyLink(UUID candidateId) {
        requireActive(candidateId);
        String link = tokens.issue(TenantContext.current().tenantId(), candidateId, null, "PRIVACY",
                PRIVACY_LINK_VALIDITY, TenantContext.current().userAccountId());
        audit.record(new BusinessAction("ISSUE_PORTAL_LINK", "rec", "candidate", candidateId, null,
                Map.of("purpose", "PRIVACY")));
        return link;
    }

    private PortalConsents view(Verified v) {
        UUID candidate = v.link().candidateId();
        Map<String, Notice> notices = capture.notices();
        List<PortalConsent> out = new ArrayList<>();
        for (String p : CandidateConsentCapture.SELF_SERVICE) {
            Notice n = notices.get(p);
            out.add(new PortalConsent(p, n == null ? null : n.version(), n == null ? null : n.titleVi(),
                    n == null ? null : n.titleEn(), n == null ? null : n.bodyVi(), n == null ? null : n.bodyEn(),
                    consents.hasConsent(candidate, p)));
        }
        return new PortalConsents(v.session(), out);
    }

    private void requireActive(UUID candidateId) {
        String status = db.jdbc().sql("select status from rec.candidate where tenant_id = :t and id = :c")
                .param("t", TenantContext.current().tenantId()).param("c", candidateId).query(String.class)
                .optional().orElseThrow(() -> ApiException.notFound("Candidate", candidateId));
        if (!"ACTIVE".equals(status)) {
            throw ApiException.conflict("candidate-not-active", "The candidate's profile is " + status);
        }
    }
}
