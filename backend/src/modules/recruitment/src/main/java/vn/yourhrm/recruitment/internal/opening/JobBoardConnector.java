package vn.yourhrm.recruitment.internal.opening;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Port to the external job boards (BR-REC-016/017; ADR-0016 integration hub; C23 connector framework of saas). One
 * adapter serves the channels it lists in {@link #channels()}; the tenant's credentials live in the saas vault, never
 * here. Which boards have partner APIs is open (Q-03): a channel without an adapter is manual (the recruiter records the
 * URL / external id). The dev adapter ({@link StubJobBoardConnector}) makes no external call.
 */
public interface JobBoardConnector {

    /** The channels this adapter publishes to (TOPCV, VIETNAMWORKS, ITVIEC, LINKEDIN, FACEBOOK ...). */
    Set<String> channels();

    /** What is sent to a board: public data of the opening only (no candidate data, no internal ids beyond ours). */
    record PostingRequest(UUID tenantId, UUID postingId, String channel, String openingCode, String titleVi,
            String titleEn, String jdVi, String jdEn, String requirements, String jobLevelCode, String salaryText,
            Instant publishAt, Instant expireAt) {
    }

    /** {@code success} false = FAILED with {@code error} (the recruiter retries). */
    record Result(boolean success, String externalId, String url, String error) {

        public static Result ok(String externalId, String url) {
            return new Result(true, externalId, url, null);
        }

        public static Result failed(String error) {
            return new Result(false, null, null, error);
        }
    }

    /** An application the board holds for one of our postings (BR-REC-017), before consent and duplicate checks. */
    record ImportedApplication(String externalApplicationId, String fullName, String email, String phone,
            String cvFileName, byte[] cvContent, Instant appliedAt) {
    }

    Result publish(PostingRequest request);

    Result unpublish(UUID tenantId, String channel, String externalId);

    /** Applications received since {@code since} (null = all) for the board posting {@code externalId}. */
    List<ImportedApplication> fetchApplications(UUID tenantId, String channel, String externalId, Instant since);
}
