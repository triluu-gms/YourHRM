package vn.yourhrm.shared.common.privacy;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * Recording side of the SaaS consent registry (BR-SAAS-080, US-SAAS-041) for a module whose data subject gives or
 * withdraws consent through the module's own channel, e.g. a candidate on the career site or in the candidate portal
 * (BR-REC-059, BR-REC-024). Implemented by the SaaS module over {@code saas.consent_record}; a change publishes
 * {@code saas.ConsentChanged} as a DPO entry does. Runs in the bound tenant ({@code TenantContext}). Modules still
 * decide with {@link ConsentChecks#hasConsent}; without an implementation a module keeps its references PENDING
 * (fail closed). Added in P2C (P2C-INTEGRATE, additive).
 */
public interface ConsentRegistry {

    /** The notice text in effect today for a purpose (the text the subject must see before consenting). */
    record Notice(String purposeCode, int version, String titleVi, String titleEn, String bodyVi, String bodyEn,
            LocalDate validFrom) {
    }

    Optional<Notice> currentNotice(String purposeCode);

    /**
     * Records consent of the subject to the notice version it saw, which must be the version in effect today
     * (otherwise 422 {@code notice-version-mismatch} / {@code no-published-notice}). Giving it again changes nothing.
     *
     * @param channel ESS (self-service: the subject on a web page), DPO or PAPER
     * @return the consent record id
     */
    UUID give(String subjectType, UUID subjectId, String purposeCode, int noticeVersion, String channel);

    /** Withdraws the current consent; false when there was none. */
    boolean withdraw(String subjectType, UUID subjectId, String purposeCode, String channel);
}
