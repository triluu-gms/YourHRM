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
}
