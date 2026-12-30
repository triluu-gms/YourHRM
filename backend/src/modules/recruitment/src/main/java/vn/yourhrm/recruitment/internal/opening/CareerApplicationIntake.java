package vn.yourhrm.recruitment.internal.opening;

import java.time.Instant;
import java.util.UUID;

/**
 * Port: an application received from the career site, the internal job board or a job board import becomes a
 * candidate + application (P-REC-04/05). The candidate module (Dev2) owns duplicate detection, files, consent and the
 * pipeline; until its API exists the {@link RecIntegrateApplicationWriter} implements this port.
 */
public interface CareerApplicationIntake {

    /**
     * @param sourceChannel         application source (CAREER_SITE, INTERNAL_BOARD, TOPCV ...)
     * @param consentNoticeVersion  privacy notice the applicant accepted (null for board imports: consent pending)
     * @param internalEmploymentId  the applicant's employment when applying internally (BR-REC-015)
     * @param screeningAnswersJson  JSON array of {code, answer}
     * @param knockoutFlag          an answer hit a knock-out value (advisory only, BR-REC-028)
     */
    record Submission(UUID openingId, UUID postingId, String sourceChannel, String familyName, String givenName,
            String fullName, String email, String phone, String screeningAnswersJson, boolean knockoutFlag,
            String consentNoticeVersion, UUID internalEmploymentId, String cvFileName, String cvMediaType,
            byte[] cvContent, String externalApplicationId, Instant appliedAt) {
    }

    /** {@code duplicate}: the candidate had already applied to this opening (nothing new was written). */
    record Receipt(UUID candidateId, UUID applicationId, boolean duplicate) {
    }

    Receipt submit(Submission submission);
}
