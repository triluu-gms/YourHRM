package vn.yourhrm.recruitment.internal.privacy;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.ConsentRegistry;
import vn.yourhrm.shared.common.privacy.ConsentRegistry.Notice;

/**
 * The candidate's own consent on the career site and in the candidate portal (BR-REC-059, BR-REC-024, C-09; P2C):
 * the notice text in effect comes from the SaaS registry, and a consent the candidate gives is written to the
 * registry ({@link ConsentRegistry}) with the channel of the entry point ({@link ConsentRegistry#CAREER_SITE} for the
 * application form, {@link ConsentRegistry#CANDIDATE_PORTAL} in the portal; SAAS-P2C-03) and mirrored on the {@code candidate_consent_ref}
 * at once (the {@code saas.ConsentChanged} event confirms it later, idempotently).
 *
 * <p>Fail closed: without the registry, without a published notice, or when the version the candidate saw is not the
 * one in effect, nothing is recorded and the reference stays PENDING, so the processing that rests on that consent
 * (the talent pool) stays blocked.
 */
@Component
public class CandidateConsentCapture {

    /** Purposes a candidate decides on by themself. GROUP_SHARING waits for Q-05; REFERRAL_CONTACT is the referral flow. */
    public static final java.util.List<String> SELF_SERVICE = java.util.List.of("APPLICATION_PROCESSING",
            "TALENT_POOL");
    private static final Logger LOG = LoggerFactory.getLogger(CandidateConsentCapture.class);

    private final ObjectProvider<ConsentRegistry> registry;
    private final CandidateConsents consents;

    CandidateConsentCapture(ObjectProvider<ConsentRegistry> registry, CandidateConsents consents) {
        this.registry = registry;
        this.consents = consents;
    }

    /** Notices in effect for the self-service purposes, keyed by candidate purpose; absent = none published. */
    public Map<String, Notice> notices() {
        Map<String, Notice> out = new LinkedHashMap<>();
        ConsentRegistry r = registry.getIfAvailable();
        if (r == null) {
            return out;
        }
        for (String p : SELF_SERVICE) {
            r.currentNotice(CandidateConsents.registryCode(p)).ifPresent(n -> out.put(p, n));
        }
        return out;
    }

    /**
     * Records the consent the candidate gave to {@code noticeVersion} (the text shown) through {@code channel}
     * ({@link ConsentRegistry#CAREER_SITE} or {@link ConsentRegistry#CANDIDATE_PORTAL}). Returns true when the
     * registry has it; false (reference PENDING) when it cannot be recorded.
     */
    public boolean give(UUID candidateId, String purpose, String noticeVersion, String channel) {
        consents.pending(candidateId, purpose);
        ConsentRegistry r = registry.getIfAvailable();
        Optional<Integer> version = version(noticeVersion);
        if (r == null || version.isEmpty()) {
            return false;
        }
        try {
            UUID id = r.give(ConsentChecks.CANDIDATE, candidateId, CandidateConsents.registryCode(purpose),
                    version.get(), channel);
            consents.changed(candidateId, id, purpose, "GIVEN", Instant.now());
            return true;
        } catch (ApiException e) {
            LOG.info("Consent {} not recorded in the registry ({}); the reference stays PENDING", purpose, e.code());
            return false;
        }
    }

    /**
     * Withdraws the candidate's consent for {@code purpose} (any time, BR-SAAS-080) through {@code channel}; false
     * when there was none.
     */
    public boolean withdraw(UUID candidateId, String purpose, String channel) {
        ConsentRegistry r = registry.getIfAvailable();
        if (r == null) {
            return false;
        }
        // the reference follows through saas.ConsentChanged (it carries the record id); decisions ask the registry
        return r.withdraw(ConsentChecks.CANDIDATE, candidateId, CandidateConsents.registryCode(purpose), channel);
    }

    /** The registry's version number of a notice version text ("3"); anything else is no version. */
    static Optional<Integer> version(String text) {
        if (text == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(Integer.parseInt(text.strip()));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
