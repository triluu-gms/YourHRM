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

    // --- Dev3: interviews, scorecards, assessments, offers (BR-REC-033..047) ---

    // --- Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports (BR-REC-048..063) ---
}
