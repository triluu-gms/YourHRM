package vn.yourhrm.shared.common.privacy;

import java.time.Instant;
import java.util.UUID;

/**
 * The consent check of the SaaS consent registry ({@code hasConsent(subject, purpose, asOf)}, BR-SAAS-080,
 * US-SAAS-041, PR-13), implemented by the SaaS module over {@code saas.consent_record}. Modules keep references only
 * and ask before every processing that rests on consent; there is no cache, so a withdrawal applies at the next call.
 * Without an implementation a module must fail closed (nobody has consented).
 */
public interface ConsentChecks {

    String PERSON = "PERSON";
    String CANDIDATE = "CANDIDATE";

    /**
     * True when the subject gave consent for {@code purpose} that was not withdrawn or expired at {@code asOf}, and no
     * notice version published since requires a new consent.
     */
    boolean hasConsent(UUID tenantId, String subjectType, UUID subjectId, String purpose, Instant asOf);
}
