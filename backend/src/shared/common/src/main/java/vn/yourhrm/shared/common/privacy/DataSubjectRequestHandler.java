package vn.yourhrm.shared.common.privacy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * SPI of the SaaS data-subject-request orchestration (BR-SAAS-081, US-SAAS-043, CO-07 runtime half): each module that
 * keeps personal data implements it once. When the DPO approves a request, SaaS publishes
 * {@code saas.DataSubjectRequestOpened}; its bus consumer calls every handler that serves the subject type and records
 * the outcome per module in {@code saas.data_subject_request.fanout_status}. A handler that throws is retried by the
 * bus; one that finished is not called again.
 *
 * <p>Handlers run with the request's tenant bound in {@code TenantContext} and no user: the DPO's approval in SaaS is
 * the authorisation. They open their own module transaction and audit their own steps.
 */
public interface DataSubjectRequestHandler {

    /** Outcomes of {@link Outcome#status()}. */
    String DONE = "DONE";
    /** Erasure restricted: records the law requires to keep stay until {@link Outcome#retainedUntil()} (legal hold). */
    String RETAINED_LEGAL = "RETAINED_LEGAL";
    /** The module refused for a stated legal reason (e.g. a live labour contract). */
    String REFUSED = "REFUSED";
    /** The module holds nothing on the subject. */
    String NOT_APPLICABLE = "NOT_APPLICABLE";

    /**
     * @param requestId   {@code saas.data_subject_request.id}
     * @param requestRef  human reference written into the module's audit
     * @param subjectType PERSON, CANDIDATE ...
     */
    record Request(UUID requestId, String requestRef, String subjectType, UUID subjectId) {
    }

    /**
     * The module's part of an access / portability package.
     *
     * @param data          sections by table, each a list of rows (the subject's own P3 values decrypted)
     * @param documentId    a human-readable rendering in Core's document service, or null
     */
    record ExportPart(String status, Map<String, List<Map<String, Object>>> data, UUID documentId,
            List<String> warnings, Instant completedAt) {
    }

    /**
     * Result of an erasure / anonymisation.
     *
     * @param mode          module-specific (People: RESTRICTED or FULL)
     * @param retainedUntil end of the legal retention of what was kept (null when nothing was kept)
     * @param reason        why the module refused or retained (shown on the legal-hold report)
     */
    record Outcome(String status, String mode, LocalDate retainedUntil, List<String> cleared, List<String> retained,
            String reason, Instant completedAt) {
    }

    /** Owner module code (schema name), the key in {@code fanout_status}. */
    String module();

    /** Subject types the module keeps data on. */
    Set<String> subjectTypes();

    /** Every record of the subject in the module (ACCESS, PORTABILITY). */
    ExportPart export(Request request);

    /** Erase what no law requires to keep, retain the rest (ERASE). */
    Outcome erase(Request request);
}
