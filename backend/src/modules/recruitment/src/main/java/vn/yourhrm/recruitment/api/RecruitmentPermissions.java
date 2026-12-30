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

    /** Staffing plans: read plans, lines and plan-vs-actual (BR-REC-001, 005). */
    public static final String PLAN_VIEW = "rec.plan.view";
    /** Staffing plans: create versions, edit lines, pre-fill, submit for approval (BR-REC-001..004, 006). */
    public static final String PLAN_UPDATE = "rec.plan.update";
    /** Budgeted cost of plan lines (aggregate compensation, P2; BR-REC-003). Every use is audited. */
    public static final String PLAN_COST_VIEW = "rec.plan.cost_view";
    /** Requisitions in the user's data scope (BR-REC-011). */
    public static final String REQUISITION_VIEW = "rec.requisition.view";
    /** Raise and edit requisitions in the user's data scope, submit them for approval (BR-REC-007..011). */
    public static final String REQUISITION_CREATE = "rec.requisition.create";
    /** Put on hold, resume, close or cancel a requisition (BR-REC-019). */
    public static final String REQUISITION_UPDATE = "rec.requisition.update";
    /** Proposed salary range of a requisition (compensation, BR-REC-032). Every use is audited. */
    public static final String REQUISITION_COMPENSATION_VIEW = "rec.requisition.compensation_view";
    /** Job openings and their postings (BR-REC-013, 016). */
    public static final String OPENING_VIEW = "rec.opening.view";
    /** Create and change openings from approved requisitions (BR-REC-013, 018). */
    public static final String OPENING_UPDATE = "rec.opening.update";
    /** Publish / unpublish postings per channel, record manual postings (BR-REC-016, 017, 019). */
    public static final String POSTING_PUBLISH = "rec.posting.publish";
    /** Internal job board in ESS, scope SELF through the ESS role (".self" convention): browse and apply (BR-REC-015). */
    public static final String INTERNAL_BOARD_SELF = "rec.internal_board.self";
    /** Career-site backend (the SSR app's service account): published openings and the apply form (BR-REC-014). */
    public static final String CAREER_SITE_SERVE = "rec.career_site.serve";
    /** Reports R-01 (plan vs actual) and R-02 (requisition status and ageing). */
    public static final String PLANNING_REPORT_VIEW = "rec.planning_report.view";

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

    /** Interviews, panels and their history for applications whose requisition org unit is in scope (BR-REC-033). */
    public static final String INTERVIEW_VIEW = "rec.interview.view";

    /** Schedule, reschedule, cancel, mark held / no-show; propose slots (BR-REC-033..035, 039). Data-scoped. */
    public static final String INTERVIEW_MANAGE = "rec.interview.manage";

    /**
     * Fill in and submit one's own scorecard and answer an interview invitation (BR-REC-036). Membership of the panel
     * is checked on every call; the scope of the grant does not widen it.
     */
    public static final String SCORECARD_SUBMIT = "rec.scorecard.submit";

    /**
     * Read every scorecard of interviews in scope, also before submitting one's own (recruiters, HR; BR-REC-036).
     * Panelists without it see the others only after submitting their own when scorecards are blind.
     */
    public static final String SCORECARD_VIEW = "rec.scorecard.view";

    /** Assessments of applications in scope (BR-REC-038). */
    public static final String ASSESSMENT_VIEW = "rec.assessment.view";
    public static final String ASSESSMENT_MANAGE = "rec.assessment.manage";

    /** Offers of applications in scope, without amounts unless {@link #OFFER_COMPENSATION_VIEW} (BR-REC-040, 032). */
    public static final String OFFER_VIEW = "rec.offer.view";

    /** Draft, validate, simulate, submit, generate the letter, send, withdraw and renegotiate offers (BR-REC-040..046). */
    public static final String OFFER_MANAGE = "rec.offer.manage";

    /**
     * The "compensation" permission of offers (BR-REC-032): offer amounts, simulation results and compa-ratio. Without
     * it amounts come masked from {@code rec.v_offer_masked}. Sensitive: every use is audited.
     */
    public static final String OFFER_COMPENSATION_VIEW = "rec.offer_compensation.view";

    /**
     * Record the candidate's answer (accept / decline / request a change) on their behalf, and renege (BR-REC-046,
     * 047). Click-to-accept by the candidate needs the candidate portal identity (C25, GAP-052).
     */
    public static final String OFFER_RESPOND = "rec.offer.respond";

    /** R-07 offer analytics and R-08 interviewer activity, data-scoped by requisition org unit. */
    public static final String SELECTION_REPORT_VIEW = "rec.selection_report.view";

    // --- Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports (BR-REC-048..063) ---

    /** Pre-boarding checklist of an application and its items, masked values (BR-REC-048/049). */
    public static final String PREBOARDING_VIEW = "rec.preboarding.view";
    /** Open the checklist, send the portal link, verify / reject / waive items (BR-REC-049). */
    public static final String PREBOARDING_VERIFY = "rec.preboarding.verify";
    /** Unmasked pre-boarding values (CCCD, MST, SI number, bank account); every view audited (NFR-REC-004). */
    public static final String PREBOARDING_VIEW_SENSITIVE = "rec.preboarding.view_sensitive";
    /** The tenant's pre-boarding checklist configuration (BR-REC-048, C-02, C-13). */
    public static final String PREBOARDING_CONFIG = "rec.preboarding_config.update";
    /** Hand-offs, People status, retry dashboard (BR-REC-050, NFR-REC-005). */
    public static final String HIRE_VIEW = "rec.hire.view";
    /** Hire, amend, withdraw, resend a hand-off (BR-REC-050..054). */
    public static final String HIRE_EXECUTE = "rec.hire.execute";
    /** Force a hire whose pre-boarding is not ready or whose work permit is not recorded, with a reason. */
    public static final String HIRE_OVERRIDE = "rec.hire.override";
    /** People's service identity pulls the P3 groups of a hand-off by hire_id (D7). */
    public static final String HIRE_HANDOFF_PULL = "rec.hire.handoff_pull";
    /** Referral programmes (BR-REC-056). */
    public static final String REFERRAL_PROGRAM_VIEW = "rec.referral_program.view";
    public static final String REFERRAL_PROGRAM_UPDATE = "rec.referral_program.update";
    /** Employee self-service: submit a referral and see own referrals' masked status (BR-REC-055, SELF scope). */
    public static final String REFERRAL_SUBMIT = "rec.referral.submit";
    /** HR view / handling of all referrals (BR-REC-055..057). */
    public static final String REFERRAL_VIEW = "rec.referral.view";
    public static final String REFERRAL_UPDATE = "rec.referral.update";
    /** Recruitment cost records (BR-REC-058). */
    public static final String COST_VIEW = "rec.cost.view";
    public static final String COST_UPDATE = "rec.cost.update";
    /** Consent references, DSR log, retention / deletion log, legal holds (BR-REC-059..062, R-12). */
    public static final String PRIVACY_VIEW = "rec.privacy.view";
    public static final String PRIVACY_UPDATE = "rec.privacy.update";
    /** Place / release a legal hold on a candidate (BR-REC-062). */
    public static final String LEGAL_HOLD_UPDATE = "rec.legal_hold.update";
    /** Open a candidate CV / document; every view logged in the Core audit (BR-REC-063). */
    public static final String CANDIDATE_DOCUMENT_VIEW = "rec.candidate_document.view";
    /** Open an identity document, health certificate or judicial record (NFR-REC-004, C-10). */
    public static final String CANDIDATE_DOCUMENT_VIEW_SENSITIVE = "rec.candidate_document.view_sensitive";
    /** Recruitment analytics R-05, R-06, R-10, R-11, R-12, R-13 and the P14 hiring statistics. */
    public static final String HIRING_REPORT_VIEW = "rec.hiring_report.view";
    /** Candidate portal signing keys: see versions, rotate (scheduled / emergency) (D-rec-dev4-02). */
    public static final String PORTAL_KEY_MANAGE = "rec.portal_key.manage";
}
