package vn.yourhrm.recruitment.api;

/**
 * Permission codes owned by Recruitment (registered through {@code RecruitmentPermissionCatalogue}; owner module
 * {@code rec}, so every code starts with {@code rec.}). One section per work slice: add codes only inside your own
 * section, so the four phase-2 dev branches merge without conflicts.
 */
public final class RecruitmentPermissions {

    private RecruitmentPermissions() {
    }

    // --- Dev1: staffing plans, requisitions, openings, postings, career site (BR-REC-001..019) ---

    // --- Dev2: candidates, applications, pipeline, screening, communications (BR-REC-020..032) ---

    /** Candidate profiles of the tenant (masked contacts, no P3 value), CV metadata, timeline (BR-REC-020/021). */
    public static final String CANDIDATE_VIEW = "rec.candidate.view";

    /** Create and change candidate profiles, upload CVs and confirm parsed fields (BR-REC-020..022). */
    public static final String CANDIDATE_MANAGE = "rec.candidate.manage";

    /**
     * Reveal a candidate's P3 data (e-mail, phone, address, identity document) and open sensitive files (health
     * certificate, judicial record, ID scan); every use is audited (NFR-REC-004, BR-REC-063).
     */
    public static final String CANDIDATE_VIEW_SENSITIVE = "rec.candidate.view_sensitive";

    /** Merge duplicate candidate profiles (human-confirmed, audited, reversible for 30 days; BR-REC-023, RK-06). */
    public static final String CANDIDATE_MERGE = "rec.candidate.merge";

    /**
     * The "compensation" permission of BR-REC-032: salary expectations of candidates (and offer amounts, Dev3 reuses
     * this code). Without it amounts are masked.
     */
    public static final String COMPENSATION_VIEW = "rec.compensation.view";

    /** Applications and their stage history, scoped by the requisition's legal entity / org unit / location. */
    public static final String APPLICATION_VIEW = "rec.application.view";

    /**
     * Applications of the openings the user is assigned to only (hiring team of the opening or requisition, panelist of
     * an interview of the application; BR-REC-032). Hiring managers and interviewers.
     */
    public static final String APPLICATION_VIEW_ASSIGNED = "rec.application.view_assigned";

    /** Create applications, answer screening questions, move stages, reject / withdraw, bulk actions (BR-REC-029). */
    public static final String APPLICATION_MANAGE = "rec.application.manage";

    /** Pipeline templates and stages, reason codes and candidate message templates (BR-REC-027/029/030). */
    public static final String PIPELINE_CONFIG_VIEW = "rec.pipeline_config.view";
    public static final String PIPELINE_CONFIG_MANAGE = "rec.pipeline_config.manage";

    /** Send candidate messages from the tenant templates, one or in bulk (BR-REC-030). */
    public static final String CANDIDATE_MESSAGE_SEND = "rec.candidate_message.send";

    /** Talent pools and their members (only candidates with valid talent-pool consent; BR-REC-024). */
    public static final String TALENT_POOL_VIEW = "rec.talent_pool.view";
    public static final String TALENT_POOL_MANAGE = "rec.talent_pool.manage";

    /** Pipeline reports R-03 funnel, R-04 time-to-fill / time-in-stage, R-09 rejection reasons (no candidate PII). */
    public static final String PIPELINE_REPORT_VIEW = "rec.pipeline_report.view";

    // --- Dev3: interviews, scorecards, assessments, offers (BR-REC-033..047) ---

    // --- Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports (BR-REC-048..063) ---
}
