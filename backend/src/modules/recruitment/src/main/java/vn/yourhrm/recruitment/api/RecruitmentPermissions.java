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
}
