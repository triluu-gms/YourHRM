package vn.yourhrm.saas.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A data subject gave or withdrew consent for a purpose (BR-SAAS-080, US-SAAS-041; integration.md: consumers People,
 * Recruitment, T&A). Pointers only: subject id, purpose, status and the notice version the subject saw. Consumers
 * that cache a consent decision drop it; the check API ({@code ConsentChecks}) stays the authority.
 *
 * @param status GIVEN or WITHDRAWN
 * @param channel ESS (employee self-service, PERSON only), DPO, PAPER, CAREER_SITE or CANDIDATE_PORTAL (CANDIDATE only,
 *     SAAS-P2C-03)
 */
public record ConsentChanged(UUID tenantId, UUID consentId, String subjectType, UUID subjectId, String purposeCode,
        String noticeVersion, String status, String channel, Instant changedAt) implements SaasEvent {

    public static final String TYPE = "saas.ConsentChanged";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public String aggregateType() {
        return "consent_record";
    }

    /** Ordered per subject: all consents of one person stay in sequence. */
    @Override
    public UUID aggregateId() {
        return subjectId;
    }

    @Override
    public LocalDate effectiveDate() {
        return null;
    }
}
